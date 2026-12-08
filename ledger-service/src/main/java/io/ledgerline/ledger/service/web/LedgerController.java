package io.ledgerline.ledger.service.web;

import io.ledgerline.ledger.application.Commands;
import io.ledgerline.ledger.application.LedgerService;
import io.ledgerline.ledger.application.Results;
import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.AccountKind;
import io.ledgerline.ledger.domain.BalancePolicy;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.Side;
import io.ledgerline.ledger.service.web.ApiModels.AccountView;
import io.ledgerline.ledger.service.web.ApiModels.AuditView;
import io.ledgerline.ledger.service.web.ApiModels.BalanceView;
import io.ledgerline.ledger.service.web.ApiModels.CaptureRequest;
import io.ledgerline.ledger.service.web.ApiModels.DriftRow;
import io.ledgerline.ledger.service.web.ApiModels.EntryRequest;
import io.ledgerline.ledger.service.web.ApiModels.HoldRequest;
import io.ledgerline.ledger.service.web.ApiModels.HoldView;
import io.ledgerline.ledger.service.web.ApiModels.OpenAccountRequest;
import io.ledgerline.ledger.service.web.ApiModels.PostedView;
import io.ledgerline.ledger.service.web.ApiModels.TransferRequest;
import io.ledgerline.ledger.service.web.ApiModels.TrialBalanceRow;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public HTTP API. Every write requires an {@code Idempotency-Key} header; a retried request gets
 * {@code 200} and the original result instead of {@code 201}, plus {@code Idempotent-Replayed: true}.
 * The client id comes from the {@code X-Client-Id} header, which the gateway sets from the
 * caller's verified JWT and strips from inbound requests.
 */
@RestController
@RequestMapping("/v1")
class LedgerController {

    private final LedgerService ledger;
    private final JdbcClient jdbc;
    private final Supplier<UUID> ids;

    LedgerController(LedgerService ledger, JdbcClient jdbc, Supplier<UUID> ids) {
        this.ledger = ledger;
        this.jdbc = jdbc;
        this.ids = ids;
    }

    @PostMapping("/accounts")
    ResponseEntity<AccountView> openAccount(@RequestBody OpenAccountRequest req) {
        AccountId id = req.id() == null ? new AccountId(ids.get()) : AccountId.of(req.id());
        BalancePolicy policy = switch (req.policy() == null ? "NON_NEGATIVE" : req.policy()) {
            case "NON_NEGATIVE" -> BalancePolicy.nonNegative();
            case "UNBOUNDED" -> BalancePolicy.unbounded();
            case "OVERDRAFT" -> BalancePolicy.overdraft(Long.parseLong(require(req.overdraftLimit(), "overdraftLimit")));
            default -> throw new IllegalArgumentException("unknown policy " + req.policy());
        };
        Account account = new Account(id, require(req.ownerRef(), "ownerRef"),
                Currency.valueOf(require(req.currency(), "currency")),
                AccountKind.valueOf(req.kind() == null ? "LIABILITY" : req.kind()), policy, Account.Status.OPEN);
        ledger.openAccount(account);
        return ResponseEntity.status(HttpStatus.CREATED).body(AccountView.of(account));
    }

    @GetMapping("/accounts/{id}/balance")
    BalanceView balance(@PathVariable String id) {
        return BalanceView.of(ledger.balance(AccountId.of(id)));
    }

    @PostMapping("/transfers")
    ResponseEntity<PostedView> transfer(@RequestHeader("X-Client-Id") Optional<String> client,
                                        @RequestHeader("Idempotency-Key") String key,
                                        @RequestBody TransferRequest req) {
        Results.Posted posted = ledger.transfer(new Commands.Transfer(idempotency(client, key),
                AccountId.of(require(req.from(), "from")), AccountId.of(require(req.to(), "to")),
                req.amount().toMoney(), req.description()));
        return created(PostedView.of(posted), posted.replayed());
    }

    @PostMapping("/entries")
    ResponseEntity<PostedView> post(@RequestHeader("X-Client-Id") Optional<String> client,
                                    @RequestHeader("Idempotency-Key") String key,
                                    @RequestBody EntryRequest req) {
        List<Commands.Leg> legs = req.legs().stream()
                .map(l -> new Commands.Leg(AccountId.of(l.account()), Side.valueOf(l.side()), l.amount().toMoney()))
                .toList();
        Results.Posted posted = ledger.post(new Commands.PostEntry(idempotency(client, key), legs, req.description()));
        return created(PostedView.of(posted), posted.replayed());
    }

    @PostMapping("/holds")
    ResponseEntity<HoldView> placeHold(@RequestHeader("X-Client-Id") Optional<String> client,
                                       @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody HoldRequest req) {
        long ttl = req.ttlSeconds() == null ? 600 : req.ttlSeconds();
        Results.HoldPlaced hold = ledger.placeHold(new Commands.PlaceHold(idempotency(client, key),
                AccountId.of(require(req.account(), "account")), req.amount().toMoney(), Duration.ofSeconds(ttl)));
        return created(new HoldView(hold.holdId().toString(), hold.replayed()), hold.replayed());
    }

    @PostMapping("/holds/{id}/capture")
    ResponseEntity<PostedView> capture(@RequestHeader("X-Client-Id") Optional<String> client,
                                       @RequestHeader("Idempotency-Key") String key,
                                       @PathVariable String id,
                                       @RequestBody CaptureRequest req) {
        Results.Posted posted = ledger.captureHold(new Commands.CaptureHold(idempotency(client, key),
                new HoldId(UUID.fromString(id)), AccountId.of(require(req.destination(), "destination")),
                Optional.ofNullable(req.amount()).map(ApiModels.Amount::toMoney)));
        return created(PostedView.of(posted), posted.replayed());
    }

    @PostMapping("/holds/{id}/void")
    ResponseEntity<Void> voidHold(@PathVariable String id) {
        ledger.voidHold(new HoldId(UUID.fromString(id)));
        return ResponseEntity.noContent().build();
    }

    /** Recomputes the books from the journal. {@code balanced} must always be true. */
    @GetMapping("/audit")
    AuditView audit() {
        List<TrialBalanceRow> trial = jdbc.sql("select currency, total_debits, total_credits, net from trial_balance order by currency")
                .query((rs, n) -> new TrialBalanceRow(rs.getString(1).trim(), rs.getLong(2), rs.getLong(3), rs.getLong(4)))
                .list();
        List<DriftRow> drift = jdbc.sql("select account_id, cached, from_postings from balance_drift")
                .query((rs, n) -> new DriftRow(rs.getString(1), rs.getLong(2), rs.getLong(3)))
                .list();
        boolean balanced = drift.isEmpty() && trial.stream().allMatch(r -> r.net() == 0);
        return new AuditView(balanced, trial, drift);
    }

    private static IdempotencyKey idempotency(Optional<String> client, String key) {
        return new IdempotencyKey(client.filter(c -> !c.isBlank()).orElse("anonymous"), key);
    }

    private static <T> ResponseEntity<T> created(T body, boolean replayed) {
        return replayed
                ? ResponseEntity.ok().header("Idempotent-Replayed", "true").body(body)
                : ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }
}
