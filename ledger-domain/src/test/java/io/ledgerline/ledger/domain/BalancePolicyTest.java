package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Ids.AccountId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BalancePolicyTest {

    @Test
    void nonNegativeAllowsExactlyZeroButNotOneMinorUnitBelow() {
        BalancePolicy policy = BalancePolicy.nonNegative();
        assertThat(policy.permits(0)).isTrue();
        assertThat(policy.permits(1)).isTrue();
        assertThat(policy.permits(-1)).isFalse();
        assertThat(policy.floorMinor()).isZero();
    }

    @Test
    void overdraftFloorIsInclusiveAtTheNegatedLimit() {
        BalancePolicy policy = BalancePolicy.overdraft(5_000);
        assertThat(policy.permits(-5_000)).isTrue();
        assertThat(policy.permits(-5_001)).isFalse();
        assertThat(policy.floorMinor()).isEqualTo(-5_000);
    }

    @Test
    void zeroOverdraftBehavesLikeNonNegative() {
        BalancePolicy policy = BalancePolicy.overdraft(0);
        assertThat(policy.permits(0)).isTrue();
        assertThat(policy.permits(-1)).isFalse();
        assertThat(policy.floorMinor()).isEqualTo(BalancePolicy.nonNegative().floorMinor());
    }

    @Test
    void negativeOverdraftLimitIsRejected() {
        assertThatThrownBy(() -> BalancePolicy.overdraft(-1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("overdraft limit");
        assertThatThrownBy(() -> BalancePolicy.overdraft(Long.MIN_VALUE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void maximumOverdraftLimitNegatesWithoutOverflow() {
        BalancePolicy policy = BalancePolicy.overdraft(Long.MAX_VALUE);
        assertThat(policy.floorMinor()).isEqualTo(-Long.MAX_VALUE);
        assertThat(policy.permits(-Long.MAX_VALUE)).isTrue();
        assertThat(policy.permits(Long.MIN_VALUE)).isFalse();
    }

    @Test
    void unboundedPermitsEveryBalanceIncludingLongMinValue() {
        BalancePolicy policy = BalancePolicy.unbounded();
        assertThat(policy.permits(Long.MIN_VALUE)).isTrue();
        assertThat(policy.permits(Long.MAX_VALUE)).isTrue();
        assertThat(policy.floorMinor()).isEqualTo(Long.MIN_VALUE);
    }

    @Test
    void factoryAccountsUseTheExpectedPolicies() {
        AccountId id = new AccountId(UUID.randomUUID());
        assertThat(Account.customerWallet(id, "alice", Currency.USD).policy())
                .isInstanceOf(BalancePolicy.NonNegative.class);
        assertThat(Account.system(id, "inflow", Currency.USD, AccountKind.ASSET).policy())
                .isInstanceOf(BalancePolicy.Unbounded.class);
    }
}
