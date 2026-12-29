package io.ledgerline.ledger.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.testing.MutableClock;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UuidV7Test {

    private final MutableClock clock = MutableClock.startingAt("2026-12-12T09:30:00.123Z");
    private final UuidV7 ids = new UuidV7(clock);

    @Test
    void setsVersionSevenAndTheRfcVariant() {
        UUID id = ids.get();
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void topFortyEightBitsAreTheClockMillis() {
        UUID id = ids.get();
        assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(clock.millis());
    }

    @Test
    void idsFromALaterMillisecondSortAfterEarlierOnes() {
        UUID earlier = ids.get();
        clock.advance(Duration.ofMillis(1));
        UUID later = ids.get();
        // Postgres orders uuid columns as unsigned bytes, which matches comparing the strings.
        assertThat(later.toString()).isGreaterThan(earlier.toString());
    }

    @Test
    void idsWithinTheSameMillisecondAreStillDistinct() {
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            seen.add(ids.get());
        }
        assertThat(seen).hasSize(1_000);
    }

    @Test
    void canonicalStringStartsWithTheMillisAsTwelveHexDigits() {
        UUID id = ids.get();
        String prefix = id.toString().substring(0, 13).replace("-", "");
        assertThat(prefix).isEqualTo(String.format("%012x", clock.millis()));
    }

    @Test
    void idsWithinTheSameMillisecondShareTheTimestampPrefix() {
        UUID first = ids.get();
        UUID second = ids.get();
        assertThat(second.getMostSignificantBits() >>> 16)
                .isEqualTo(first.getMostSignificantBits() >>> 16);
        assertThat(second.toString()).startsWith(first.toString().substring(0, 13));
    }
}
