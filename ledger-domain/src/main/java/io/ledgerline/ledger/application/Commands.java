package io.ledgerline.ledger.application;

import io.ledgerline.ledger.application.port.IdempotencyKey;
import io.ledgerline.ledger.domain.Ids.AccountId;
import io.ledgerline.ledger.domain.Ids.HoldId;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.ledger.domain.Side;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Write commands accepted by {@link LedgerService}. Each command can render itself as a canonical
 * string; its SHA-256 is the fingerprint stored with the idempotency key.
 */
public final class Commands {

    private Commands() {}

    public sealed interface Command {
        IdempotencyKey idempotencyKey();

        /** Deterministic, field-ordered description of the request body. */
        String canonical();
    }

    /** Move money between two accounts of the same currency. */
    public record Transfer(IdempotencyKey idempotencyKey, AccountId from, AccountId to, Money amount, String description)
            implements Command {
        public Transfer {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(amount, "amount");
            description = description == null ? "" : description;
            if (from.equals(to)) {
                throw new IllegalArgumentException("cannot transfer from an account to itself");
            }
        }

        @Override
        public String canonical() {
            return "transfer|%s|%s|%d|%s|%s".formatted(from, to, amount.minor(), amount.currency(), description);
        }
    }

    public record Leg(AccountId account, Side side, Money amount) {
        public Leg {
            Objects.requireNonNull(account, "account");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(amount, "amount");
        }
    }

    /** Post an arbitrary balanced entry, for example the four legs of an FX conversion. */
    public record PostEntry(IdempotencyKey idempotencyKey, List<Leg> legs, String description) implements Command {
        public PostEntry {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            legs = List.copyOf(legs);
            description = description == null ? "" : description;
        }

        @Override
        public String canonical() {
            return "post|" + legs.stream()
                    .map(l -> "%s:%s:%d:%s".formatted(l.account(), l.side(), l.amount().minor(), l.amount().currency()))
                    .collect(Collectors.joining(",")) + "|" + description;
        }
    }

    public record PlaceHold(IdempotencyKey idempotencyKey, AccountId account, Money amount, Duration ttl)
            implements Command {
        public PlaceHold {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(account, "account");
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(ttl, "ttl");
            if (ttl.isNegative() || ttl.isZero()) {
                throw new IllegalArgumentException("hold ttl must be positive");
            }
        }

        @Override
        public String canonical() {
            return "hold|%s|%d|%s|%d".formatted(account, amount.minor(), amount.currency(), ttl.toMillis());
        }
    }

    /** Capture a pending hold into {@code destination}; {@code amount} empty means the full hold. */
    public record CaptureHold(IdempotencyKey idempotencyKey, HoldId holdId, AccountId destination, Optional<Money> amount)
            implements Command {
        public CaptureHold {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(holdId, "holdId");
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(amount, "amount");
        }

        @Override
        public String canonical() {
            return "capture|%s|%s|%s".formatted(holdId, destination,
                    amount.map(m -> m.minor() + ":" + m.currency()).orElse("full"));
        }
    }
}
