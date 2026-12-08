package io.ledgerline.payments.adapter.fx;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.ledgerline.contracts.fx.v1.CreateQuoteRequest;
import io.ledgerline.contracts.fx.v1.FxServiceGrpc;
import io.ledgerline.contracts.fx.v1.GetQuoteRequest;
import io.ledgerline.contracts.fx.v1.Quote;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.payments.saga.Ports;
import io.ledgerline.payments.saga.StepFailure;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/** The saga's FX port over gRPC, with a per-call deadline and status-code classification. */
public final class FxGrpcClient implements Ports.Fx {

    private final FxServiceGrpc.FxServiceBlockingStub stub;
    private final Duration deadline;

    public FxGrpcClient(FxServiceGrpc.FxServiceBlockingStub stub, Duration deadline) {
        this.stub = stub;
        this.deadline = deadline;
    }

    @Override
    public Ports.Quote createQuote(Currency source, Currency target, long sourceMinor) {
        try {
            Quote quote = stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS).createQuote(CreateQuoteRequest.newBuilder()
                    .setSourceCurrency(source.name())
                    .setTargetCurrency(target.name())
                    .setSourceAmountMinor(sourceMinor)
                    .build());
            return toPort(quote);
        } catch (StatusRuntimeException e) {
            throw classify(e, false);
        }
    }

    @Override
    public Ports.Quote getQuote(String quoteId) {
        try {
            return toPort(stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                    .getQuote(GetQuoteRequest.newBuilder().setQuoteId(quoteId).build()));
        } catch (StatusRuntimeException e) {
            throw classify(e, true);
        }
    }

    static StepFailure classify(StatusRuntimeException e, boolean lookup) {
        Status.Code code = e.getStatus().getCode();
        String message = "fx " + code + ": " + e.getStatus().getDescription();
        return switch (code) {
            case FAILED_PRECONDITION, NOT_FOUND -> lookup
                    ? new StepFailure.QuoteExpired(message)
                    : new StepFailure.Permanent("fx_rejected", message);
            case INVALID_ARGUMENT, PERMISSION_DENIED, UNAUTHENTICATED, UNIMPLEMENTED, OUT_OF_RANGE, ALREADY_EXISTS ->
                    new StepFailure.Permanent("fx_rejected", message);
            default -> new StepFailure.Transient(message, e);
        };
    }

    private static Ports.Quote toPort(Quote q) {
        return new Ports.Quote(q.getQuoteId(), q.getTargetAmountMinor(), Instant.ofEpochMilli(q.getExpiresAtEpochMs()));
    }
}
