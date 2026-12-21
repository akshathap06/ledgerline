package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SideTest {

    @Test
    void debitAndCreditAreEachOthersOpposite() {
        assertThat(Side.DEBIT.opposite()).isEqualTo(Side.CREDIT);
        assertThat(Side.CREDIT.opposite()).isEqualTo(Side.DEBIT);
    }

    @ParameterizedTest
    @EnumSource(Side.class)
    void oppositeIsAnInvolutionAndNeverTheSameSide(Side side) {
        assertThat(side.opposite()).isNotEqualTo(side);
        assertThat(side.opposite().opposite()).isEqualTo(side);
    }

    @Test
    void namesArePinnedBecauseTheDatabaseApiAndOutboxStoreThem() {
        // PostgresLedgerStore and OutboxSerializer write side().name(); LedgerController parses with valueOf.
        assertThat(Side.values()).extracting(Side::name).containsExactly("DEBIT", "CREDIT");
    }

    @Test
    void parsingIsCaseSensitive() {
        assertThat(Side.valueOf("DEBIT")).isEqualTo(Side.DEBIT);
        assertThatThrownBy(() -> Side.valueOf("debit")).isInstanceOf(IllegalArgumentException.class);
    }
}
