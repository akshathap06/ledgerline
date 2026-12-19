package io.ledgerline.ledger.application.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class IdempotencyRecordTest {

    private static final IdempotencyKey KEY = new IdempotencyKey("shop", "order-42");
    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void eachRequiredFieldFailsFastNamingTheMissingField() {
        assertThatThrownBy(() -> new IdempotencyRecord(null, "fp", "r1", AT))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("key");
        assertThatThrownBy(() -> new IdempotencyRecord(KEY, null, "r1", AT))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("fingerprint");
        assertThatThrownBy(() -> new IdempotencyRecord(KEY, "fp", null, AT))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("resultId");
        assertThatThrownBy(() -> new IdempotencyRecord(KEY, "fp", "r1", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("createdAt");
    }

    @Test
    void recordsWithTheSameFieldsAreEqual() {
        IdempotencyRecord a = new IdempotencyRecord(KEY, "fp", "r1", AT);
        IdempotencyRecord b = new IdempotencyRecord(new IdempotencyKey("shop", "order-42"), "fp", "r1", AT);

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
    }

    @Test
    void aDifferentFingerprintOrResultMakesADifferentRecord() {
        IdempotencyRecord base = new IdempotencyRecord(KEY, "fp", "r1", AT);

        assertThat(new IdempotencyRecord(KEY, "other", "r1", AT)).isNotEqualTo(base);
        assertThat(new IdempotencyRecord(KEY, "fp", "r2", AT)).isNotEqualTo(base);
    }
}
