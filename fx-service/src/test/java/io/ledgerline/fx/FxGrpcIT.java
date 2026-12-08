package io.ledgerline.fx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.ledgerline.contracts.fx.v1.CreateQuoteRequest;
import io.ledgerline.contracts.fx.v1.FxServiceGrpc;
import io.ledgerline.contracts.fx.v1.GetQuoteRequest;
import io.ledgerline.contracts.fx.v1.Quote;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.AutoConfigureTestGrpcTransport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.grpc.client.ImportGrpcClients;

/** Calls the real gRPC service through an in-process transport. */
@SpringBootTest(properties = "ledgerline.fx.volatility=0")
@AutoConfigureTestGrpcTransport
@ImportGrpcClients(types = FxServiceGrpc.FxServiceBlockingStub.class)
class FxGrpcIT {

    @Autowired
    FxServiceGrpc.FxServiceBlockingStub fx;

    @Test
    void quoteRoundTrip() {
        Quote quote = fx.createQuote(CreateQuoteRequest.newBuilder()
                .setSourceCurrency("USD").setTargetCurrency("EUR").setSourceAmountMinor(100_00).build());

        assertThat(quote.getTargetAmountMinor()).isBetween(91_00L, 92_10L);
        assertThat(fx.getQuote(GetQuoteRequest.newBuilder().setQuoteId(quote.getQuoteId()).build())).isEqualTo(quote);
    }

    @Test
    void mapsDomainOutcomesToStatusCodes() {
        assertThatThrownBy(() -> fx.createQuote(CreateQuoteRequest.newBuilder()
                .setSourceCurrency("USD").setTargetCurrency("XYZ").setSourceAmountMinor(1).build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));

        assertThatThrownBy(() -> fx.getQuote(GetQuoteRequest.newBuilder().setQuoteId("missing").build()))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.NOT_FOUND));
    }
}
