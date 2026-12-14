package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AccountKindTest {

    @Test
    void assetsAndExpensesAreDebitNormalTheRestCreditNormal() {
        assertThat(AccountKind.ASSET.normalSide()).isEqualTo(Side.DEBIT);
        assertThat(AccountKind.EXPENSE.normalSide()).isEqualTo(Side.DEBIT);
        assertThat(AccountKind.LIABILITY.normalSide()).isEqualTo(Side.CREDIT);
        assertThat(AccountKind.EQUITY.normalSide()).isEqualTo(Side.CREDIT);
        assertThat(AccountKind.REVENUE.normalSide()).isEqualTo(Side.CREDIT);
    }

    @ParameterizedTest
    @EnumSource(AccountKind.class)
    void postingOnTheNormalSideIncreasesAndTheOppositeSideDecreases(AccountKind kind) {
        assertThat(kind.signedDelta(kind.normalSide(), 1_250)).isEqualTo(1_250);
        assertThat(kind.signedDelta(kind.normalSide().opposite(), 1_250)).isEqualTo(-1_250);
    }

    @Test
    void fundingAWalletRaisesBothCashAndTheWallet() {
        long amount = 10_000;
        assertThat(AccountKind.ASSET.signedDelta(Side.DEBIT, amount)).isEqualTo(amount);
        assertThat(AccountKind.LIABILITY.signedDelta(Side.CREDIT, amount)).isEqualTo(amount);
    }

    @Test
    void zeroAmountIsZeroOnEitherSide() {
        assertThat(AccountKind.ASSET.signedDelta(Side.CREDIT, 0)).isZero();
        assertThat(AccountKind.LIABILITY.signedDelta(Side.DEBIT, 0)).isZero();
    }

    @Test
    void oppositeSideDeltaOfLongMinValueOverflowsInsteadOfWrapping() {
        assertThatThrownBy(() -> AccountKind.LIABILITY.signedDelta(Side.DEBIT, Long.MIN_VALUE))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void sideOppositeIsAnInvolution() {
        for (Side side : Side.values()) {
            assertThat(side.opposite()).isNotEqualTo(side);
            assertThat(side.opposite().opposite()).isEqualTo(side);
        }
    }
}
