package io.ledgerline.ledger.application.port;

import java.util.Objects;

/**
 * A client-chosen key that makes a write safe to retry. Keys are scoped per client, so two
 * clients that both pick "order-42" never collide.
 */
public record IdempotencyKey(String client, String key) {

    public IdempotencyKey {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(key, "key");
        if (client.isBlank() || key.isBlank()) {
            throw new IllegalArgumentException("idempotency client and key must be non-blank");
        }
        if (key.length() > 255) {
            throw new IllegalArgumentException("idempotency key longer than 255 characters");
        }
    }

    @Override
    public String toString() {
        return client + "/" + key;
    }
}
