package io.ledgerline.fx;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.ledgerline.contracts.fx.v1.CreateQuoteRequest;
import io.ledgerline.contracts.fx.v1.FxServiceGrpc;
import io.ledgerline.contracts.fx.v1.GetQuoteRequest;
import io.ledgerline.contracts.fx.v1.Quote;
import io.ledgerline.ledger.domain.Currency;
import org.springframework.grpc.server.service.GrpcService;

/** gRPC adapter over {@link QuoteBook}. Maps domain outcomes to canonical gRPC status codes. */
@GrpcService
class FxGrpcService extends FxServiceGrpc.FxServiceImplBase {

    private final QuoteBook quotes;

    FxGrpcService(QuoteBook quotes) {
        this.quotes = quotes;
    }

    @Override
    public void createQuote(CreateQuoteRequest request, StreamObserver<Quote> response) {
        try {
            QuoteBook.Quote quote = quotes.create(currency(request.getSourceCurrency()), currency(request.getTargetCurrency()),
                    request.getSourceAmountMinor());
            response.onNext(toProto(quote));
            response.onCompleted();
        } catch (IllegalArgumentException e) {
            response.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
        }
    }

    @Override
    public void getQuote(GetQuoteRequest request, StreamObserver<Quote> response) {
        switch (quotes.find(request.getQuoteId())) {
            case QuoteBook.Lookup.Found found -> {
                response.onNext(toProto(found.quote()));
                response.onCompleted();
            }
            case QuoteBook.Lookup.Expired expired -> response.onError(Status.FAILED_PRECONDITION
                    .withDescription("quote " + expired.quote().id() + " expired at " + expired.quote().expiresAt()).asRuntimeException());
            case QuoteBook.Lookup.Unknown unknown -> response.onError(Status.NOT_FOUND
                    .withDescription("no quote " + request.getQuoteId()).asRuntimeException());
        }
    }

    private static Currency currency(String code) {
        try {
            return Currency.valueOf(code);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unsupported currency '" + code + "'", e);
        }
    }

    private static Quote toProto(QuoteBook.Quote q) {
        return Quote.newBuilder()
                .setQuoteId(q.id())
                .setSourceCurrency(q.source().name())
                .setTargetCurrency(q.target().name())
                .setSourceAmountMinor(q.sourceMinor())
                .setTargetAmountMinor(q.targetMinor())
                .setRate(q.rate().toPlainString())
                .setExpiresAtEpochMs(q.expiresAt().toEpochMilli())
                .build();
    }
}
