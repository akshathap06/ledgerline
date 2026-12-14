package io.ledgerline.ledger.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Money;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FingerprintTest {

    private static final AccountId FROM = new AccountId(UUID.fromString("00000000-0000-7000-8000-000000000001"));
    private static final AccountId TO = new AccountId(UUID.fromString("00000000-0000-7000-8000-000000000002"));

    private static Commands.Transfer transfer(String client, String key, String amount, String description) {
        return new Commands.Transfer(
                new IdempotencyKey(client, key), FROM, TO, Money.of(amount, Currency.USD), description);
    }

    @Test
    void isLowercaseHexSha256OfTheCanonicalForm() {
        String fingerprint = Fingerprint.of(transfer("acme", "k1", "12.34", "rent"));

        assertThat(fingerprint).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    void ignoresTheIdempotencyKeySoTheSameBodyUnderAnotherKeyMatches() {
        assertThat(Fingerprint.of(transfer("acme", "k1", "12.34", "rent")))
                .isEqualTo(Fingerprint.of(transfer("other", "k2", "12.34", "rent")));
    }

    @Test
    void changesWhenAnyBodyFieldChanges() {
        String base = Fingerprint.of(transfer("acme", "k1", "12.34", "rent"));

        assertThat(Fingerprint.of(transfer("acme", "k1", "12.35", "rent"))).isNotEqualTo(base);
        assertThat(Fingerprint.of(transfer("acme", "k1", "12.34", "Rent"))).isNotEqualTo(base);
    }

    @Test
    void nullAndEmptyDescriptionProduceTheSameFingerprint() {
        assertThat(Fingerprint.of(transfer("acme", "k1", "1.00", null)))
                .isEqualTo(Fingerprint.of(transfer("acme", "k1", "1.00", "")));
    }
}
