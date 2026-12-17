package io.ledgerline.payments.saga;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class StepFailureTest {

    @Test
    void hierarchyIsSealedToExactlyTheThreeOutcomesTheSagaHandles() {
        assertThat(StepFailure.class.isSealed()).isTrue();

        Set<Class<?>> permitted = Arrays.stream(StepFailure.class.getPermittedSubclasses())
                .collect(Collectors.toSet());

        assertThat(permitted).containsExactlyInAnyOrder(
                StepFailure.Transient.class, StepFailure.Permanent.class, StepFailure.QuoteExpired.class);
    }

    @Test
    void failuresAreUncheckedSoPortsCanThrowThemWithoutDeclaring() {
        assertThat(RuntimeException.class).isAssignableFrom(StepFailure.class);
    }

    @Test
    void transientKeepsTheUnderlyingCauseForLogging() {
        IOException cause = new IOException("connection refused");

        StepFailure.Transient failure = new StepFailure.Transient("ledger unreachable", cause);

        assertThat(failure).hasMessage("ledger unreachable").hasCause(cause);
    }

    @Test
    void permanentCarriesTheDownstreamErrorCodeAndNoCause() {
        StepFailure.Permanent failure = new StepFailure.Permanent("insufficient_funds", "balance too low");

        assertThat(failure.code()).isEqualTo("insufficient_funds");
        assertThat(failure).hasMessage("balance too low").hasNoCause();
    }

    @Test
    void quoteExpiredHasOnlyAMessage() {
        StepFailure.QuoteExpired failure = new StepFailure.QuoteExpired("quote q-1 expired");

        assertThat(failure).hasMessage("quote q-1 expired").hasNoCause();
    }
}
