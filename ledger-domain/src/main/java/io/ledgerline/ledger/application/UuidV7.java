package io.ledgerline.ledger.application;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * RFC 9562 version 7 UUIDs: a 48-bit millisecond timestamp followed by random bits.
 *
 * <p>Ledger tables are append-only and indexed by id. Random v4 ids scatter inserts across the
 * whole B-tree; v7 ids are roughly time-ordered, so new rows land at the right edge of the index
 * and pages stay hot in cache.
 */
public final class UuidV7 implements Supplier<UUID> {

    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public UuidV7(Clock clock) {
        this.clock = clock;
    }

    @Override
    public UUID get() {
        long millis = clock.millis();
        long randA = random.nextInt(1 << 12);
        long msb = (millis << 16) | (0x7L << 12) | randA;
        long lsb = (random.nextLong() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }
}
