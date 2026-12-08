package io.ledgerline.ledger.domain;

import io.ledgerline.ledger.domain.Ids.AccountId;
import java.util.Objects;

/**
 * A ledger account. Accounts never store a balance of their own: the balance is always the sum
 * of the account's postings, and any cached balance is a projection that can be rebuilt.
 */
public record Account(
        AccountId id,
        String ownerRef,
        Currency currency,
        AccountKind kind,
        BalancePolicy policy,
        Status status) {

    public enum Status {
        OPEN,
        FROZEN,
        CLOSED
    }

    public Account {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(ownerRef, "ownerRef");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(status, "status");
    }

    public static Account customerWallet(AccountId id, String owner, Currency currency) {
        return new Account(id, owner, currency, AccountKind.LIABILITY, BalancePolicy.nonNegative(), Status.OPEN);
    }

    public static Account system(AccountId id, String name, Currency currency, AccountKind kind) {
        return new Account(id, name, currency, kind, BalancePolicy.unbounded(), Status.OPEN);
    }

    public boolean canPost() {
        return status == Status.OPEN;
    }
}
