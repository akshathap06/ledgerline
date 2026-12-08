package io.ledgerline.payments.saga;

import io.ledgerline.ledger.adapter.memory.InMemoryLedgerStore;
import io.ledgerline.ledger.application.Commands;
import io.ledgerline.ledger.application.LedgerService;
import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.AccountKind;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.LedgerException;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.domain.Side;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The saga's ledger port backed by the real ledger core running in memory, so saga tests
 * exercise genuine double-entry, idempotency and hold semantics rather than a mock.
 */
public final class LedgerFake implements Ports.Ledger {

    public final InMemoryLedgerStore store = new InMemoryLedgerStore();
    public final LedgerService ledger;
    private final Map<Currency, UUID> clearing = new EnumMap<>(Currency.class);

    public LedgerFake(Clock clock) {
        this.ledger = new LedgerService(store, clock);
    }

    public UUID openWallet(String owner, Currency currency, String funding) {
        UUID id = UUID.randomUUID();
        ledger.openAccount(Account.customerWallet(new AccountId(id), owner, currency));
        if (funding != null) {
            UUID inflow = UUID.randomUUID();
            ledger.openAccount(Account.system(new AccountId(inflow), "inflow-" + owner, currency, AccountKind.ASSET));
            ledger.transfer(new Commands.Transfer(new IdempotencyKey("setup", "fund-" + id), new AccountId(inflow), new AccountId(id),
                    Money.of(funding, currency), "funding"));
        }
        return id;
    }

    public Money balance(UUID account) {
        return ledger.balance(new AccountId(account)).posted();
    }

    public Money held(UUID account) {
        return ledger.balance(new AccountId(account)).held();
    }

    @Override
    public UUID placeHold(String key, UUID account, long minor, Currency currency, Duration ttl) {
        return call(() -> ledger.placeHold(new Commands.PlaceHold(new IdempotencyKey("payments", key), new AccountId(account),
                Money.ofMinor(minor, currency), ttl)).holdId().value());
    }

    @Override
    public void captureHold(String key, UUID hold, UUID destination, long minor, Currency currency) {
        call(() -> ledger.captureHold(new Commands.CaptureHold(new IdempotencyKey("payments", key), new HoldId(hold),
                new AccountId(destination), Optional.of(Money.ofMinor(minor, currency)))));
    }

    @Override
    public void post(String key, List<Ports.Leg> legs, String description) {
        call(() -> ledger.post(new Commands.PostEntry(new IdempotencyKey("payments", key), legs.stream()
                .map(l -> new Commands.Leg(new AccountId(l.account()), l.debit() ? Side.DEBIT : Side.CREDIT, Money.ofMinor(l.minor(), l.currency())))
                .toList(), description)));
    }

    @Override
    public void voidHold(UUID hold) {
        call(() -> {
            ledger.voidHold(new HoldId(hold));
            return null;
        });
    }

    @Override
    public synchronized UUID clearingAccount(Currency currency) {
        return clearing.computeIfAbsent(currency, c -> {
            UUID id = UUID.randomUUID();
            ledger.openAccount(Account.system(new AccountId(id), "fx-clearing-" + c, c, AccountKind.ASSET));
            return id;
        });
    }

    private static <T> T call(Supplier<T> ledgerCall) {
        try {
            return ledgerCall.get();
        } catch (LedgerException refused) {
            throw new StepFailure.Permanent(refused.code(), refused.getMessage());
        }
    }
}
