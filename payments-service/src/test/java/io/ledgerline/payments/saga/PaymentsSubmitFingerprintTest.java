package io.ledgerline.payments.saga;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Currency;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentsSubmitFingerprintTest {

    private static final UUID PAYER = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID PAYEE = UUID.fromString("00000000-0000-7000-8000-000000000002");

    private static Payments.Submit submit(String client, String key, UUID payer, UUID payee, long minor,
                                          Currency source, Currency target) {
        return new Payments.Submit(client, key, payer, payee, minor, source, target);
    }

    private static Payments.Submit base() {
        return submit("web", "pay-1", PAYER, PAYEE, 10_00, Currency.USD, Currency.EUR);
    }

    @Test
    void fingerprintIsLowercaseSha256Hex() {
        assertThat(base().fingerprint()).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    void fingerprintIsDeterministicForTheSameBody() {
        assertThat(base().fingerprint()).isEqualTo(base().fingerprint());
    }

    @Test
    void clientAndIdempotencyKeyAreNotPartOfTheBodyFingerprint() {
        // The key scopes the lookup; the fingerprint only detects a different body under that key.
        Payments.Submit otherScope = submit("mobile", "pay-2", PAYER, PAYEE, 10_00, Currency.USD, Currency.EUR);

        assertThat(otherScope.fingerprint()).isEqualTo(base().fingerprint());
    }

    @Test
    void everyBodyFieldChangesTheFingerprint() {
        String original = base().fingerprint();

        assertThat(submit("web", "pay-1", PAYEE, PAYER, 10_00, Currency.USD, Currency.EUR).fingerprint())
                .as("swapped payer and payee").isNotEqualTo(original);
        assertThat(submit("web", "pay-1", PAYER, PAYEE, 10_01, Currency.USD, Currency.EUR).fingerprint())
                .as("amount off by one minor unit").isNotEqualTo(original);
        assertThat(submit("web", "pay-1", PAYER, PAYEE, 10_00, Currency.GBP, Currency.EUR).fingerprint())
                .as("source currency").isNotEqualTo(original);
        assertThat(submit("web", "pay-1", PAYER, PAYEE, 10_00, Currency.USD, Currency.USD).fingerprint())
                .as("target currency").isNotEqualTo(original);
    }

    @Test
    void sourceAndTargetCurrencyArePositionalNotInterchangeable() {
        Payments.Submit usdToEur = submit("web", "pay-1", PAYER, PAYEE, 10_00, Currency.USD, Currency.EUR);
        Payments.Submit eurToUsd = submit("web", "pay-1", PAYER, PAYEE, 10_00, Currency.EUR, Currency.USD);

        assertThat(usdToEur.fingerprint()).isNotEqualTo(eurToUsd.fingerprint());
    }
}
