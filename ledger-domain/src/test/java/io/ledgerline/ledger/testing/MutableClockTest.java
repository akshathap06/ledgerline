package io.ledgerline.ledger.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class MutableClockTest {

    private static final Instant START = Instant.parse("2026-12-08T10:00:00Z");

    @Test
    void standsStillUntilAdvanced() {
        MutableClock clock = new MutableClock(START);
        assertThat(clock.instant()).isEqualTo(START);
        assertThat(clock.instant()).isEqualTo(START);
        assertThat(clock.millis()).isEqualTo(START.toEpochMilli());
    }

    @Test
    void advanceAccumulatesAndKeepsNanosecondPrecision() {
        MutableClock clock = MutableClock.startingAt("2026-12-08T10:00:00Z");
        clock.advance(Duration.ofMinutes(5));
        clock.advance(Duration.ofNanos(1));
        assertThat(clock.instant()).isEqualTo(START.plus(Duration.ofMinutes(5)).plusNanos(1));
    }

    @Test
    void zeroAdvanceIsANoOp() {
        MutableClock clock = new MutableClock(START);
        clock.advance(Duration.ZERO);
        assertThat(clock.instant()).isEqualTo(START);
    }

    @Test
    void zoneIsAlwaysUtcAndWithZoneSharesTheSameTimeline() {
        MutableClock clock = new MutableClock(START);
        var tokyo = clock.withZone(ZoneId.of("Asia/Tokyo"));
        assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
        assertThat(tokyo).isSameAs(clock);
        clock.advance(Duration.ofSeconds(30));
        assertThat(tokyo.instant()).isEqualTo(START.plusSeconds(30));
    }
}
