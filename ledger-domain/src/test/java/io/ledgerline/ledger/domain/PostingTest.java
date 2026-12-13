package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Ids.AccountId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PostingTest {

    private static final AccountId ACCOUNT = new AccountId(UUID.randomUUID());

    @Test
    void factoriesSetTheSideAndKeepTheAmount() {
        Money amount = Money.of("12.34", Currency.USD);

        Posting debit = Posting.debit(ACCOUNT, amount);
        Posting credit = Posting.credit(ACCOUNT, amount);

        assertThat(debit.side()).isEqualTo(Side.DEBIT);
        assertThat(credit.side()).isEqualTo(Side.CREDIT);
        assertThat(debit.amount()).isEqualTo(amount);
        assertThat(credit.account()).isEqualTo(ACCOUNT);
    }

    @Test
    void smallestPositiveAmountIsAcceptedIncludingOneYen() {
        assertThat(Posting.debit(ACCOUNT, Money.ofMinor(1, Currency.USD)).amount().minor()).isEqualTo(1);
        assertThat(Posting.credit(ACCOUNT, Money.of("1", Currency.JPY)).amount().minor()).isEqualTo(1);
    }

    @Test
    void zeroAmountIsRejectedBecauseAZeroLegMovesNothing() {
        assertThatThrownBy(() -> Posting.debit(ACCOUNT, Money.zero(Currency.EUR)))
                .isInstanceOf(LedgerException.InvalidAmount.class)
                .hasMessageContaining("0.00 EUR");
    }

    @Test
    void negativeAmountIsRejectedSoDirectionIsCarriedOnlyBySide() {
        assertThatThrownBy(() -> Posting.credit(ACCOUNT, Money.ofMinor(-500, Currency.GBP)))
                .isInstanceOf(LedgerException.InvalidAmount.class);
    }

    @Test
    void nullComponentsAreRejectedWithTheFieldName() {
        Money amount = Money.ofMinor(100, Currency.USD);
        assertThatThrownBy(() -> new Posting(null, Side.DEBIT, amount))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("account");
        assertThatThrownBy(() -> new Posting(ACCOUNT, null, amount))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("side");
        assertThatThrownBy(() -> new Posting(ACCOUNT, Side.CREDIT, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("amount");
    }

    @Test
    void oppositeSideFlipsAndIsItsOwnInverse() {
        assertThat(Side.DEBIT.opposite()).isEqualTo(Side.CREDIT);
        assertThat(Side.CREDIT.opposite()).isEqualTo(Side.DEBIT);
        for (Side side : Side.values()) {
            assertThat(side.opposite().opposite()).isEqualTo(side);
        }
    }
}
