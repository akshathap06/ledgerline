package io.ledgerline.ledger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.application.Commands.CaptureHold;
import io.ledgerline.ledger.application.Commands.Leg;
import io.ledgerline.ledger.application.Commands.PlaceHold;
import io.ledgerline.ledger.application.Commands.PostEntry;
import io.ledgerline.ledger.application.Commands.Transfer;
import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.domain.Side;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CommandsTest {

    private static final IdempotencyKey KEY = new IdempotencyKey("shop", "order-42");
    private static final AccountId A = new AccountId(UUID.fromString("00000000-0000-0000-0000-00000000000a"));
    private static final AccountId B = new AccountId(UUID.fromString("00000000-0000-0000-0000-00000000000b"));
    private static final Money TEN_USD = Money.of("10.00", Currency.USD);

    @Test
    void transferToTheSameAccountIsRejected() {
        assertThatThrownBy(() -> new Transfer(KEY, A, A, TEN_USD, "loop"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("itself");
    }

    @Test
    void nullDescriptionCanonicalizesLikeAnEmptyOne() {
        Transfer withNull = new Transfer(KEY, A, B, TEN_USD, null);
        Transfer withEmpty = new Transfer(KEY, A, B, TEN_USD, "");

        assertThat(withNull.description()).isEmpty();
        assertThat(withNull.canonical()).isEqualTo(withEmpty.canonical());
    }

    @Test
    void transferCanonicalUsesMinorUnitsAndCurrency() {
        assertThat(new Transfer(KEY, A, B, TEN_USD, "rent").canonical())
                .isEqualTo("transfer|" + A + "|" + B + "|1000|USD|rent");
    }

    @Test
    void postEntryCopiesLegsAndKeepsTheirOrderInTheCanonicalForm() {
        List<Leg> legs = new ArrayList<>(List.of(
                new Leg(A, Side.DEBIT, TEN_USD), new Leg(B, Side.CREDIT, TEN_USD)));
        PostEntry entry = new PostEntry(KEY, legs, "fx");
        legs.clear();

        assertThat(entry.legs()).hasSize(2);
        PostEntry reversed = new PostEntry(KEY, List.of(
                new Leg(B, Side.CREDIT, TEN_USD), new Leg(A, Side.DEBIT, TEN_USD)), "fx");
        assertThat(entry.canonical()).isNotEqualTo(reversed.canonical());
    }

    @Test
    void holdTtlMustBeStrictlyPositive() {
        assertThatThrownBy(() -> new PlaceHold(KEY, A, TEN_USD, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlaceHold(KEY, A, TEN_USD, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new PlaceHold(KEY, A, TEN_USD, Duration.ofMillis(1)).canonical()).endsWith("|1");
    }

    @Test
    void fullAndExplicitCaptureHaveDifferentCanonicalForms() {
        HoldId hold = new HoldId(UUID.randomUUID());

        String full = new CaptureHold(KEY, hold, B, Optional.empty()).canonical();
        String partial = new CaptureHold(KEY, hold, B, Optional.of(TEN_USD)).canonical();

        assertThat(full).endsWith("|full");
        assertThat(partial).endsWith("|1000:USD");
    }
}
