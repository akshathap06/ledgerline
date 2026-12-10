package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HoldTest {

    private static final Instant CREATED = Instant.parse("2026-12-08T10:00:00Z");
    private static final Instant EXPIRES = CREATED.plus(Duration.ofMinutes(5));

    private static Hold hold(Money amount, Instant expiresAt, Hold.Status status) {
        return new Hold(new HoldId(UUID.randomUUID()), new AccountId(UUID.randomUUID()), amount, CREATED, expiresAt, status);
    }

    private static Hold pending() {
        return hold(Money.of("40.00", Currency.USD), EXPIRES, Hold.Status.PENDING);
    }

    @Test
    void expiryIsExclusiveSoAHoldStopsReservingFundsAtExactlyExpiresAt() {
        Hold hold = pending();
        assertThat(hold.isActiveAt(CREATED)).isTrue();
        assertThat(hold.isActiveAt(EXPIRES.minusNanos(1))).isTrue();
        assertThat(hold.isActiveAt(EXPIRES)).isFalse();
        assertThat(hold.isActiveAt(EXPIRES.plusNanos(1))).isFalse();
    }

    @Test
    void capturedOrVoidedHoldIsNeverActiveEvenBeforeExpiry() {
        assertThat(pending().withStatus(Hold.Status.CAPTURED).isActiveAt(CREATED)).isFalse();
        assertThat(pending().withStatus(Hold.Status.VOIDED).isActiveAt(CREATED)).isFalse();
    }

    @Test
    void withStatusKeepsEveryOtherField() {
        Hold hold = pending();
        Hold voided = hold.withStatus(Hold.Status.VOIDED);
        assertThat(voided.status()).isEqualTo(Hold.Status.VOIDED);
        assertThat(voided.id()).isEqualTo(hold.id());
        assertThat(voided.account()).isEqualTo(hold.account());
        assertThat(voided.amount()).isEqualTo(hold.amount());
        assertThat(voided.expiresAt()).isEqualTo(hold.expiresAt());
    }

    @Test
    void rejectsZeroAndNegativeAmounts() {
        assertThatThrownBy(() -> hold(Money.zero(Currency.USD), EXPIRES, Hold.Status.PENDING))
                .isInstanceOf(LedgerException.InvalidAmount.class);
        assertThatThrownBy(() -> hold(Money.of("-1", Currency.JPY), EXPIRES, Hold.Status.PENDING))
                .isInstanceOf(LedgerException.InvalidAmount.class);
    }

    @Test
    void rejectsAHoldThatExpiresTheInstantItIsCreated() {
        assertThatThrownBy(() -> hold(Money.of("1.00", Currency.USD), CREATED, Hold.Status.PENDING))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
