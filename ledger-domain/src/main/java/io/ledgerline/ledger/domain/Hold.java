package io.ledgerline.ledger.domain;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import java.time.Instant;
import java.util.Objects;

/**
 * A reservation of funds on an account, the way a card authorization works: the money stays in
 * the account but is no longer available to spend. A pending hold is later captured (turned
 * into a journal entry), voided, or left to expire.
 */
public record Hold(HoldId id, AccountId account, Money amount, Instant createdAt, Instant expiresAt, Status status) {

    public enum Status {
        PENDING,
        CAPTURED,
        VOIDED
    }

    public Hold {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(status, "status");
        if (!amount.isPositive()) {
            throw new LedgerException.InvalidAmount("hold amount must be positive, got " + amount);
        }
        if (!expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("hold must expire after it is created");
        }
    }

    /** A hold reduces the available balance only while it is pending and not yet expired. */
    public boolean isActiveAt(Instant now) {
        return status == Status.PENDING && now.isBefore(expiresAt);
    }

    public Hold withStatus(Status next) {
        return new Hold(id, account, amount, createdAt, expiresAt, next);
    }
}
