package io.ledgerline.ledger.domain;

import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;

/**
 * Every way a ledger operation can be refused. The hierarchy is sealed so adapters (REST, gRPC)
 * can map each case to a status code with an exhaustive switch, and the compiler flags any new
 * case that has no mapping.
 */
public abstract sealed class LedgerException extends RuntimeException {

    private final String code;

    protected LedgerException(String code, String message) {
        super(message);
        this.code = code;
    }

    /** Stable machine-readable error code, safe to expose to API clients. */
    public String code() {
        return code;
    }

    public static final class AccountNotFound extends LedgerException {
        public AccountNotFound(AccountId id) {
            super("account_not_found", "account " + id + " does not exist");
        }
    }

    public static final class AccountAlreadyExists extends LedgerException {
        public AccountAlreadyExists(AccountId id) {
            super("account_already_exists", "account " + id + " already exists");
        }
    }

    public static final class AccountNotOpen extends LedgerException {
        public AccountNotOpen(AccountId id, Account.Status status) {
            super("account_not_open", "account " + id + " is " + status);
        }
    }

    public static final class CurrencyMismatch extends LedgerException {
        public CurrencyMismatch(Currency expected, Currency actual) {
            super("currency_mismatch", "expected " + expected + " but got " + actual);
        }
    }

    public static final class InsufficientFunds extends LedgerException {
        public InsufficientFunds(AccountId id, long availableMinor, long requestedMinor) {
            super("insufficient_funds",
                    "account %s has %d available, needs %d".formatted(id, availableMinor, requestedMinor));
        }
    }

    public static final class UnbalancedEntry extends LedgerException {
        public UnbalancedEntry(String message) {
            super("unbalanced_entry", message);
        }
    }

    public static final class InvalidAmount extends LedgerException {
        public InvalidAmount(String message) {
            super("invalid_amount", message);
        }
    }

    public static final class IdempotencyConflict extends LedgerException {
        public IdempotencyConflict(String key) {
            super("idempotency_conflict",
                    "idempotency key " + key + " was already used with a different request body");
        }
    }

    public static final class HoldNotFound extends LedgerException {
        public HoldNotFound(HoldId id) {
            super("hold_not_found", "hold " + id + " does not exist");
        }
    }

    public static final class HoldNotPending extends LedgerException {
        public HoldNotPending(HoldId id, Hold.Status status) {
            super("hold_not_pending", "hold " + id + " is already " + status);
        }
    }

    public static final class HoldExpired extends LedgerException {
        public HoldExpired(HoldId id) {
            super("hold_expired", "hold " + id + " has expired");
        }
    }

    public static final class CaptureExceedsHold extends LedgerException {
        public CaptureExceedsHold(HoldId id, Money held, Money requested) {
            super("capture_exceeds_hold", "hold " + id + " is for " + held + ", cannot capture " + requested);
        }
    }
}
