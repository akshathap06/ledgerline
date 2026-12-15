package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.EntryId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IdsTest {

    private static final String RAW = "0190f3a2-7c41-7d3e-9b2a-5f1e8c0d4a17";

    @Test
    void accountIdParsesAndPrintsTheCanonicalUuid() {
        AccountId id = AccountId.of(RAW);

        assertThat(id.value()).isEqualTo(UUID.fromString(RAW));
        assertThat(id).hasToString(RAW);
        assertThat(AccountId.of(RAW)).isEqualTo(id).hasSameHashCodeAs(id);
    }

    @Test
    void accountIdRejectsMalformedText() {
        assertThatThrownBy(() -> AccountId.of("not-a-uuid")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyIdRejectsANullValue() {
        assertThatThrownBy(() -> new AccountId(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EntryId(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new HoldId(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void accountOrderIsTheSameWhicheverWayRoundTheTransferRuns() {
        // Lock ordering only prevents deadlock if A->B and B->A sort their accounts identically.
        AccountId a = AccountId.of("00000000-0000-0000-0000-000000000001");
        AccountId b = AccountId.of("00000000-0000-0000-0000-000000000002");

        List<AccountId> forward = new ArrayList<>(List.of(a, b));
        List<AccountId> backward = new ArrayList<>(List.of(b, a));
        Collections.sort(forward);
        Collections.sort(backward);

        assertThat(forward).containsExactly(a, b).isEqualTo(backward);
        assertThat(a.compareTo(AccountId.of(a.toString()))).isZero();
    }

    @Test
    void accountOrderFollowsUuidOrderEvenWhereItIsNotLexicographic() {
        // UUID compares its halves as signed longs, so an id with the top bit set sorts first.
        // That is fine for locking: it only has to be total and the same in every transaction.
        AccountId high = AccountId.of("80000000-0000-0000-0000-000000000000");
        AccountId low = AccountId.of("00000000-0000-0000-0000-000000000000");

        assertThat(high.compareTo(low)).isEqualTo(high.value().compareTo(low.value())).isNegative();
        assertThat(low.compareTo(high)).isPositive();
    }

    @Test
    void entryAndHoldIdsWithTheSameUuidAreDistinctTypes() {
        UUID uuid = UUID.fromString(RAW);

        assertThat((Object) new EntryId(uuid)).isNotEqualTo(new HoldId(uuid));
        assertThat(new EntryId(uuid)).hasToString(RAW);
        assertThat(new HoldId(uuid)).hasToString(RAW);
    }
}
