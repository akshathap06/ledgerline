package io.ledgerline.payments.adapter.fx;

import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.ledgerline.payments.saga.StepFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FxGrpcClientTest {

    private static StatusRuntimeException status(Status.Code code, String description) {
        return Status.fromCode(code).withDescription(description).asRuntimeException();
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"FAILED_PRECONDITION", "NOT_FOUND"})
    void lookupOfGoneQuoteMeansQuoteExpiredSoTheSagaRequotes(Status.Code code) {
        StepFailure failure = FxGrpcClient.classify(status(code, "quote q-1 expired"), true);

        assertThat(failure).isInstanceOf(StepFailure.QuoteExpired.class)
                .hasMessage("fx " + code + ": quote q-1 expired");
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"FAILED_PRECONDITION", "NOT_FOUND"})
    void sameCodesWhenCreatingAQuoteAreAPermanentRejection(Status.Code code) {
        StepFailure failure = FxGrpcClient.classify(status(code, "pair not offered"), false);

        assertThat(failure).isInstanceOf(StepFailure.Permanent.class);
        assertThat(((StepFailure.Permanent) failure).code()).isEqualTo("fx_rejected");
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {
            "INVALID_ARGUMENT", "PERMISSION_DENIED", "UNAUTHENTICATED", "UNIMPLEMENTED", "OUT_OF_RANGE", "ALREADY_EXISTS"})
    void callerErrorsArePermanentForBothCreateAndLookup(Status.Code code) {
        for (boolean lookup : new boolean[] {false, true}) {
            StepFailure failure = FxGrpcClient.classify(status(code, "bad request"), lookup);

            assertThat(failure).isInstanceOf(StepFailure.Permanent.class);
            assertThat(((StepFailure.Permanent) failure).code()).isEqualTo("fx_rejected");
        }
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {
            "UNAVAILABLE", "DEADLINE_EXCEEDED", "RESOURCE_EXHAUSTED", "INTERNAL", "UNKNOWN", "ABORTED", "CANCELLED"})
    void infrastructureErrorsAreTransientAndKeepTheGrpcCause(Status.Code code) {
        StatusRuntimeException cause = status(code, "connection reset");

        StepFailure failure = FxGrpcClient.classify(cause, true);

        assertThat(failure).isInstanceOf(StepFailure.Transient.class).hasCause(cause);
    }

    @Test
    void missingDescriptionIsRenderedAsNullRatherThanThrowing() {
        StepFailure failure = FxGrpcClient.classify(Status.UNAVAILABLE.asRuntimeException(), false);

        assertThat(failure).hasMessage("fx UNAVAILABLE: null");
    }
}
