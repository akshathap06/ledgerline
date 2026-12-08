package io.ledgerline.fx;

import io.ledgerline.ledger.domain.Currency;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issues and remembers quotes. A quote fixes the rate and the converted amount at creation, so
 * the payer and the payee see exactly the numbers that were quoted, however the market moves.
 */
public final class QuoteBook {

    public record Quote(String id, Currency source, Currency target, long sourceMinor, long targetMinor,
                        BigDecimal rate, Instant expiresAt) {}

    public sealed interface Lookup {
        record Found(Quote quote) implements Lookup {}

        record Expired(Quote quote) implements Lookup {}

        record Unknown() implements Lookup {}
    }

    private final RateBook rates;
    private final Clock clock;
    private final Duration ttl;
    private final BigDecimal spread;
    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();

    /**
     * @param spreadBps the service's margin in basis points, taken by quoting slightly below mid.
     */
    public QuoteBook(RateBook rates, Clock clock, Duration ttl, int spreadBps) {
        this.rates = rates;
        this.clock = clock;
        this.ttl = ttl;
        this.spread = BigDecimal.ONE.subtract(BigDecimal.valueOf(spreadBps, 4));
    }

    public Quote create(Currency source, Currency target, long sourceMinor) {
        if (sourceMinor <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (source == target) {
            throw new IllegalArgumentException("source and target currency are the same");
        }
        BigDecimal rate = rates.mid(source, target).multiply(spread, MathContext.DECIMAL64).setScale(8, RoundingMode.HALF_EVEN);
        long targetMinor = convert(sourceMinor, source, target, rate);
        if (targetMinor <= 0) {
            throw new IllegalArgumentException("amount is too small to convert");
        }
        Quote quote = new Quote(UUID.randomUUID().toString(), source, target, sourceMinor, targetMinor, rate,
                clock.instant().plus(ttl));
        quotes.put(quote.id(), quote);
        return quote;
    }

    public Lookup find(String id) {
        Quote quote = quotes.get(id);
        if (quote == null) {
            return new Lookup.Unknown();
        }
        return clock.instant().isBefore(quote.expiresAt()) ? new Lookup.Found(quote) : new Lookup.Expired(quote);
    }

    /** Drops quotes that expired more than a minute ago, so memory stays bounded. */
    public int evictExpired() {
        Instant cutoff = clock.instant().minus(Duration.ofMinutes(1));
        int before = quotes.size();
        quotes.values().removeIf(q -> q.expiresAt().isBefore(cutoff));
        return before - quotes.size();
    }

    /**
     * Converts minor units across currencies with different scales, rounding half-even once,
     * at the very end. Example: 1000 JPY (scale 0) at 0.0061 USD/JPY is 6.10 USD = 610 cents.
     */
    static long convert(long sourceMinor, Currency source, Currency target, BigDecimal rate) {
        BigDecimal sourceUnits = BigDecimal.valueOf(sourceMinor, source.scale());
        return sourceUnits.multiply(rate)
                .setScale(target.scale(), RoundingMode.HALF_EVEN)
                .movePointRight(target.scale())
                .longValueExact();
    }
}
