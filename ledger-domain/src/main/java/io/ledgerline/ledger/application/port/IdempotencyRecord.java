package io.ledgerline.ledger.application.port;

import java.time.Instant;
import java.util.Objects;

/**
 * What the ledger remembers about a completed idempotent request: a fingerprint of the request
 * body, so a reused key with a different body is rejected, and the id of what the request
 * created, so a retry gets back the original result.
 */
public record IdempotencyRecord(IdempotencyKey key, String fingerprint, String resultId, Instant createdAt) {

    public IdempotencyRecord {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(fingerprint, "fingerprint");
        Objects.requireNonNull(resultId, "resultId");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
