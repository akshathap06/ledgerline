package io.ledgerline.payments.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.function.DoubleSupplier;
import org.junit.jupiter.api.Test;

class SagaEngineBackoffTest {

    private static SagaEngine engine(Duration base, Duration max, DoubleSupplier jitter) {
        return new SagaEngine(new InMemoryPaymentStore(), null, Clock.systemUTC(), "worker-1", 5,
                base, max, jitter);
    }

    @Test
    void ceilingDoublesPerAttemptUntilTheMaxDelay() {
        SagaEngine e = engine(Duration.ofMillis(200), Duration.ofSeconds(30), () -> 1.0);

        assertThat(e.backoff(0)).isEqualTo(Duration.ofMillis(200));
        assertThat(e.backoff(1)).isEqualTo(Duration.ofMillis(400));
        assertThat(e.backoff(7)).isEqualTo(Duration.ofMillis(25_600));
        assertThat(e.backoff(8)).isEqualTo(Duration.ofSeconds(30));
        assertThat(e.backoff(1_000)).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void jitterScalesTheCeilingUniformly() {
        SagaEngine e = engine(Duration.ofMillis(200), Duration.ofSeconds(30), () -> 0.5);

        assertThat(e.backoff(2)).isEqualTo(Duration.ofMillis(400));
        assertThat(e.backoff(9)).isEqualTo(Duration.ofSeconds(15));
    }

    @Test
    void zeroJitterStillWaitsAtLeastOneMillisecond() {
        SagaEngine e = engine(Duration.ofMillis(200), Duration.ofSeconds(30), () -> 0.0);

        assertThat(e.backoff(0)).isEqualTo(Duration.ofMillis(1));
        assertThat(e.backoff(5)).isEqualTo(Duration.ofMillis(1));
    }

    @Test
    void shiftIsCappedAtTwentySoLargeAttemptsCannotOverflow() {
        Duration base = Duration.ofDays(1);
        SagaEngine e = engine(base, Duration.ofDays(10_000_000), () -> 1.0);

        Duration atTwenty = e.backoff(20);
        assertThat(atTwenty).isEqualTo(Duration.ofMillis(base.toMillis() << 20));
        assertThat(e.backoff(63)).isEqualTo(atTwenty);
        assertThat(e.backoff(Integer.MAX_VALUE)).isEqualTo(atTwenty);
    }

    @Test
    void drivingAnUnknownPaymentIsRejected() {
        SagaEngine e = engine(Duration.ofMillis(200), Duration.ofSeconds(30), () -> 1.0);
        UUID missing = UUID.randomUUID();

        assertThatThrownBy(() -> e.drive(missing))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(missing.toString());
    }
}
