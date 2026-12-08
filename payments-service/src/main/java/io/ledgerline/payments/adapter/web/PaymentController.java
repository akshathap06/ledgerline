package io.ledgerline.payments.adapter.web;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.payments.saga.Payment;
import io.ledgerline.payments.saga.Payments;
import io.ledgerline.payments.saga.Ports;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Payments API. {@code POST /v1/payments} answers {@code 201} once the saga has finished,
 * {@code 202} if it is still in flight (the background worker finishes it), and {@code 200} for a
 * retried request; {@code GET /v1/payments/{id}} shows the state and the full transition history.
 */
@RestController
@RequestMapping("/v1/payments")
class PaymentController {

    record Amount(String value, String currency) {}

    record PaymentRequest(String payer, String payee, Amount amount, String targetCurrency) {}

    record TransitionView(String from, String to, String detail, String at) {}

    record PaymentView(String id, String state, String payer, String payee, Amount amount, Amount converted,
                       String failure, int requotes, List<TransitionView> history) {}

    private final Payments payments;
    private final Ports.Store store;
    private final JdbcClient jdbc;

    PaymentController(Payments payments, Ports.Store store, JdbcClient jdbc) {
        this.payments = payments;
        this.store = store;
        this.jdbc = jdbc;
    }

    @PostMapping
    ResponseEntity<PaymentView> pay(@RequestHeader("X-Client-Id") Optional<String> client,
                                    @RequestHeader("Idempotency-Key") String key,
                                    @RequestBody PaymentRequest req) {
        if (req.payer() == null || req.payee() == null || req.amount() == null) {
            throw new IllegalArgumentException("payer, payee and amount are required");
        }
        Currency source = Currency.valueOf(req.amount().currency());
        Currency target = req.targetCurrency() == null ? source : Currency.valueOf(req.targetCurrency());
        long minor = new BigDecimal(req.amount().value()).movePointRight(source.scale()).longValueExact();

        Payments.Submitted submitted = payments.submit(new Payments.Submit(client.filter(c -> !c.isBlank()).orElse("anonymous"),
                key, UUID.fromString(req.payer()), UUID.fromString(req.payee()), minor, source, target));
        Payment p = submitted.payment();
        HttpStatus status = submitted.replayed() ? HttpStatus.OK : p.state().terminal() ? HttpStatus.CREATED : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).location(URI.create("/v1/payments/" + p.id())).body(view(p));
    }

    @GetMapping("/{id}")
    ResponseEntity<PaymentView> get(@PathVariable String id) {
        return store.find(UUID.fromString(id)).map(p -> ResponseEntity.ok(view(p))).orElse(ResponseEntity.notFound().build());
    }

    private PaymentView view(Payment p) {
        List<TransitionView> history = jdbc.sql("select from_state, to_state, detail, at from payment_transitions where payment_id = :id order by seq")
                .param("id", p.id())
                .query((rs, n) -> new TransitionView(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, java.time.OffsetDateTime.class).toInstant().toString()))
                .list();
        Amount converted = p.targetMinor() == null ? null
                : new Amount(BigDecimal.valueOf(p.targetMinor(), p.targetCurrency().scale()).toPlainString(), p.targetCurrency().name());
        return new PaymentView(p.id().toString(), p.state().name(), p.payer().toString(), p.payee().toString(),
                new Amount(BigDecimal.valueOf(p.sourceMinor(), p.sourceCurrency().scale()).toPlainString(), p.sourceCurrency().name()),
                converted, p.failure(), p.requotes(), history);
    }

    @ExceptionHandler(Payments.IdempotencyConflict.class)
    ProblemDetail conflict(Payments.IdempotencyConflict e) {
        return problem(422, "idempotency_conflict", e.getMessage());
    }

    @ExceptionHandler({IllegalArgumentException.class, ArithmeticException.class})
    ProblemDetail invalid(RuntimeException e) {
        return problem(400, "invalid_request", e.getMessage());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ProblemDetail missingHeader(MissingRequestHeaderException e) {
        return problem(400, "missing_header", e.getHeaderName() + " header is required");
    }

    private static ProblemDetail problem(int status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(org.springframework.http.HttpStatusCode.valueOf(status), detail);
        problem.setTitle(code);
        problem.setProperty("code", code);
        return problem;
    }
}
