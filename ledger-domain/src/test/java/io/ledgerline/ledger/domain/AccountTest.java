package io.ledgerline.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.ledgerline.ledger.domain.Account.Status;
import io.ledgerline.ledger.domain.Ids.AccountId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AccountTest {

    private static final AccountId ID = new AccountId(UUID.fromString("00000000-0000-7000-8000-000000000001"));

    @Test
    void customerWalletIsAnOpenNonNegativeLiability() {
        Account wallet = Account.customerWallet(ID, "cust_42", Currency.EUR);

        assertThat(wallet.kind()).isEqualTo(AccountKind.LIABILITY);
        assertThat(wallet.policy()).isInstanceOf(BalancePolicy.NonNegative.class);
        assertThat(wallet.status()).isEqualTo(Status.OPEN);
        assertThat(wallet.ownerRef()).isEqualTo("cust_42");
        assertThat(wallet.currency()).isEqualTo(Currency.EUR);
        assertThat(wallet.canPost()).isTrue();
    }

    @Test
    void systemAccountIsUnboundedAndKeepsTheRequestedKind() {
        Account clearing = Account.system(ID, "settlement:clearing", Currency.JPY, AccountKind.ASSET);

        assertThat(clearing.kind()).isEqualTo(AccountKind.ASSET);
        assertThat(clearing.policy()).isInstanceOf(BalancePolicy.Unbounded.class);
        assertThat(clearing.policy().permits(Long.MIN_VALUE)).isTrue();
        assertThat(clearing.canPost()).isTrue();
    }

    @Test
    void onlyOpenAccountsCanPost() {
        Account wallet = Account.customerWallet(ID, "cust_42", Currency.USD);

        for (Status status : Status.values()) {
            Account withStatus = new Account(
                    wallet.id(), wallet.ownerRef(), wallet.currency(), wallet.kind(), wallet.policy(), status);
            assertThat(withStatus.canPost()).as("canPost for %s", status).isEqualTo(status == Status.OPEN);
        }
    }

    @Test
    void everyComponentIsRequiredAndNamedInTheError() {
        BalancePolicy policy = BalancePolicy.nonNegative();
        AccountKind kind = AccountKind.LIABILITY;
        Currency usd = Currency.USD;

        assertThatNullPointerException()
                .isThrownBy(() -> new Account(null, "o", usd, kind, policy, Status.OPEN))
                .withMessage("id");
        assertThatNullPointerException()
                .isThrownBy(() -> new Account(ID, null, usd, kind, policy, Status.OPEN))
                .withMessage("ownerRef");
        assertThatNullPointerException()
                .isThrownBy(() -> new Account(ID, "o", null, kind, policy, Status.OPEN))
                .withMessage("currency");
        assertThatNullPointerException()
                .isThrownBy(() -> new Account(ID, "o", usd, null, policy, Status.OPEN))
                .withMessage("kind");
        assertThatNullPointerException()
                .isThrownBy(() -> new Account(ID, "o", usd, kind, null, Status.OPEN))
                .withMessage("policy");
        assertThatNullPointerException()
                .isThrownBy(() -> new Account(ID, "o", usd, kind, policy, null))
                .withMessage("status");
    }
}
