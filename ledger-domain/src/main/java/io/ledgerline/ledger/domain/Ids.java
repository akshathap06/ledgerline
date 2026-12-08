package io.ledgerline.ledger.domain;

import java.util.Objects;
import java.util.UUID;

/** Strongly typed identifiers, so an entry id can never be passed where an account id belongs. */
public final class Ids {

    private Ids() {}

    public record AccountId(UUID value) implements Comparable<AccountId> {
        public AccountId {
            Objects.requireNonNull(value, "value");
        }

        public static AccountId of(String value) {
            return new AccountId(UUID.fromString(value));
        }

        /**
         * Account ids are totally ordered so that every transaction locks the accounts it
         * touches in the same order. Two transfers A→B and B→A then cannot deadlock.
         */
        @Override
        public int compareTo(AccountId other) {
            return value.compareTo(other.value);
        }

        @Override
        public String toString() {
            return value.toString();
        }
    }

    public record EntryId(UUID value) {
        public EntryId {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public String toString() {
            return value.toString();
        }
    }

    public record HoldId(UUID value) {
        public HoldId {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public String toString() {
            return value.toString();
        }
    }
}
