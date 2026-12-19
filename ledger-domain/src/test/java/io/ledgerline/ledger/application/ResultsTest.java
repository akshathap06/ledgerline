package io.ledgerline.ledger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.application.Results.Posted;
import io.ledgerline.ledger.domain.Ids.EntryId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ResultsTest {

    @Test
    void replayedFromParsesTheStoredResultIdAndMarksTheResultReplayed() {
        UUID id = UUID.fromString("0193c0de-7a2b-7c3d-8e4f-0123456789ab");

        Posted posted = Posted.replayedFrom(id.toString());

        assertThat(posted.entryId()).isEqualTo(new EntryId(id));
        assertThat(posted.replayed()).isTrue();
    }

    @Test
    void replayedFromRejectsAStoredResultIdThatIsNotAUuid() {
        // The idempotency table stores result ids as text; a corrupted row must fail loudly
        // instead of replaying a made-up entry id to the client.
        assertThatThrownBy(() -> Posted.replayedFrom("not-a-uuid"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aReplayedResultIsNotEqualToAFreshPostOfTheSameEntry() {
        UUID id = UUID.fromString("0193c0de-7a2b-7c3d-8e4f-0123456789ab");

        assertThat(Posted.replayedFrom(id.toString())).isNotEqualTo(new Posted(new EntryId(id), false));
    }
}
