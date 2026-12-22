package io.ledgerline.fx;

import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.ledgerline.contracts.fx.v1.CreateQuoteRequest;
import io.ledgerline.contracts.fx.v1.GetQuoteRequest;
import io.ledgerline.contracts.fx.v1.Quote;
import io.ledgerline.ledger.testing.MutableClock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for the gRPC adapter without a server: proto mapping and status codes for each lookup outcome. */
class FxGrpcServiceTest {

    private final MutableClock clock = MutableClock.startingAt("2026-12-08T10:00:00Z");
    private final QuoteBook book = new QuoteBook(new RateBook(0), clock, Duration.ofSeconds(30), 0);
    private final FxGrpcService service = new FxGrpcService(book);

    @Test
    void createQuoteCopiesEveryDomainFieldIntoTheProto() {
        Capture created = new Capture();
        service.createQuote(request("USD", "EUR", 100_00), created);

        Quote proto = created.single();
        QuoteBook.Quote domain = ((QuoteBook.Lookup.Found) book.find(proto.getQuoteId())).quote();
        assertThat(proto.getSourceCurrency()).isEqualTo("USD");
        assertThat(proto.getTargetCurrency()).isEqualTo("EUR");
        assertThat(proto.getSourceAmountMinor()).isEqualTo(100_00);
        assertThat(proto.getTargetAmountMinor()).isEqualTo(domain.targetMinor());
        assertThat(proto.getRate()).isEqualTo(domain.rate().toPlainString()).doesNotContain("E");
        assertThat(proto.getExpiresAtEpochMs()).isEqualTo(clock.instant().plusSeconds(30).toEpochMilli());
    }

    @Test
    void unsupportedCurrencyIsInvalidArgumentNamingTheCode() {
        Capture created = new Capture();
        service.createQuote(request("XYZ", "EUR", 100), created);

        assertThat(created.status().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
        assertThat(created.status().getDescription()).contains("unsupported currency 'XYZ'");
    }

    @Test
    void expiredQuoteIsFailedPreconditionNotNotFound() {
        Capture created = new Capture();
        service.createQuote(request("USD", "EUR", 100_00), created);
        String id = created.single().getQuoteId();

        clock.advance(Duration.ofSeconds(30));
        Capture fetched = new Capture();
        service.getQuote(GetQuoteRequest.newBuilder().setQuoteId(id).build(), fetched);

        assertThat(fetched.status().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION);
        assertThat(fetched.status().getDescription()).contains(id).contains("expired");
    }

    private static CreateQuoteRequest request(String source, String target, long minor) {
        return CreateQuoteRequest.newBuilder()
                .setSourceCurrency(source).setTargetCurrency(target).setSourceAmountMinor(minor).build();
    }

    /** Records what the adapter sends; each RPC must end in exactly one of onCompleted or onError. */
    private static final class Capture implements StreamObserver<Quote> {
        final List<Quote> values = new ArrayList<>();
        Throwable error;
        boolean completed;

        @Override public void onNext(Quote value) { values.add(value); }
        @Override public void onError(Throwable t) { error = t; }
        @Override public void onCompleted() { completed = true; }

        Quote single() {
            assertThat(error).isNull();
            assertThat(completed).isTrue();
            assertThat(values).hasSize(1);
            return values.getFirst();
        }

        Status status() {
            assertThat(values).isEmpty();
            assertThat(completed).isFalse();
            assertThat(error).isNotNull();
            return Status.fromThrowable(error);
        }
    }
}
