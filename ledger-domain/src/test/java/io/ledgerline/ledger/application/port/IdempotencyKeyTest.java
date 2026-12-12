package io.ledgerline.ledger.application.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class IdempotencyKeyTest {

    @Test
    void keyOfExactly255CharactersIsAcceptedAnd256IsRejected() {
        assertThat(new IdempotencyKey("shop", "k".repeat(255)).key()).hasSize(255);

        assertThatThrownBy(() -> new IdempotencyKey("shop", "k".repeat(256)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("255");
    }

    @Test
    void blankOrWhitespaceOnlyClientAndKeyAreRejected() {
        assertThatThrownBy(() -> new IdempotencyKey("", "order-42")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IdempotencyKey("shop", " \t")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullClientOrKeyFailsFastNamingTheMissingField() {
        assertThatThrownBy(() -> new IdempotencyKey(null, "order-42"))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("client");
        assertThatThrownBy(() -> new IdempotencyKey("shop", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("key");
    }

    @Test
    void sameKeyUnderDifferentClientsIsADistinctKey() {
        IdempotencyKey a = new IdempotencyKey("shop-a", "order-42");
        IdempotencyKey b = new IdempotencyKey("shop-b", "order-42");

        assertThat(a).isNotEqualTo(b);
        assertThat(a).isEqualTo(new IdempotencyKey("shop-a", "order-42"));
        assertThat(a).hasToString("shop-a/order-42");
    }
}
