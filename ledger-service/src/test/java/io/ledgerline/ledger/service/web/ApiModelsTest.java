package io.ledgerline.ledger.service.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.application.Results;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.AccountKind;
import io.ledgerline.ledger.domain.BalancePolicy;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Money;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Pins the wire format of amounts and account views: decimal strings, never floats or exponents. */
class ApiModelsTest {

    private static final AccountId ACCOUNT = new AccountId(UUID.fromString("00000000-0000-7000-8000-000000000001"));

    @Test
    void amountsKeepTheCurrencyScaleAsAPlainDecimalString() {
        assertThat(ApiModels.Amount.of(Money.ofMinor(1_000, Currency.USD)).value()).isEqualTo("10.00");
        assertThat(ApiModels.Amount.of(Money.ofMinor(1_500, Currency.JPY)).value()).isEqualTo("1500");
        assertThat(ApiModels.Amount.of(Money.ofMinor(-5, Currency.EUR)).value()).isEqualTo("-0.05");
        assertThat(ApiModels.Amount.of(Money.ofMinor(100_000_000_000L, Currency.USD)).value())
                .isEqualTo("1000000000.00")
                .doesNotContain("E");
    }

    @Test
    void amountRoundTripsThroughMoney() {
        Money money = Money.ofMinor(12_345, Currency.GBP);
        ApiModels.Amount amount = ApiModels.Amount.of(money);

        assertThat(amount.currency()).isEqualTo("GBP");
        assertThat(amount.toMoney()).isEqualTo(money);
    }

    @Test
    void amountWithoutValueOrCurrencyIsRejected() {
        assertThatThrownBy(() -> new ApiModels.Amount(null, "USD").toMoney())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("value and a currency");
        assertThatThrownBy(() -> new ApiModels.Amount("1.00", null).toMoney())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void amountWithUnknownCurrencyOrExcessPrecisionIsRejected() {
        assertThatThrownBy(() -> new ApiModels.Amount("1.00", "usd").toMoney())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ApiModels.Amount("1.5", "JPY").toMoney())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void accountViewNamesEachBalancePolicy() {
        assertThat(view(BalancePolicy.nonNegative()).policy()).isEqualTo("NON_NEGATIVE");
        assertThat(view(BalancePolicy.overdraft(5_000)).policy()).isEqualTo("OVERDRAFT");
        assertThat(view(BalancePolicy.unbounded()).policy()).isEqualTo("UNBOUNDED");
    }

    @Test
    void accountViewUsesEnumNamesAndTheBareUuid() {
        ApiModels.AccountView view = ApiModels.AccountView.of(Account.customerWallet(ACCOUNT, "user-42", Currency.INR));

        assertThat(view.id()).isEqualTo("00000000-0000-7000-8000-000000000001");
        assertThat(view.ownerRef()).isEqualTo("user-42");
        assertThat(view.currency()).isEqualTo("INR");
        assertThat(view.kind()).isEqualTo("LIABILITY");
        assertThat(view.status()).isEqualTo("OPEN");
    }

    @Test
    void balanceViewFormatsEveryComponent() {
        Results.Balance balance = new Results.Balance(
                ACCOUNT, Money.ofMinor(1_000, Currency.USD), Money.ofMinor(250, Currency.USD), Money.ofMinor(750, Currency.USD));

        ApiModels.BalanceView view = ApiModels.BalanceView.of(balance);

        assertThat(view.account()).isEqualTo(ACCOUNT.toString());
        assertThat(view.posted().value()).isEqualTo("10.00");
        assertThat(view.held().value()).isEqualTo("2.50");
        assertThat(view.available().value()).isEqualTo("7.50");
    }

    private static ApiModels.AccountView view(BalancePolicy policy) {
        return ApiModels.AccountView.of(
                new Account(ACCOUNT, "treasury", Currency.USD, AccountKind.ASSET, policy, Account.Status.OPEN));
    }
}
