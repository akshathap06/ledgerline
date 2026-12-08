package io.ledgerline.payments.saga;

import io.ledgerline.ledger.domain.Currency;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Fixed-rate FX with real quote expiry, and a switch to simulate the service being down. */
public final class FxFake implements Ports.Fx {

    private final Clock clock;
    private final Duration ttl;
    private final Map<String, Ports.Quote> quotes = new HashMap<>();
    public volatile boolean down;
    int created;

    public FxFake(Clock clock, Duration ttl) {
        this.clock = clock;
        this.ttl = ttl;
    }

    /** USD->EUR 0.92, EUR->USD 1.08, anything else 1.5; enough to make amounts differ. */
    static BigDecimal rate(Currency source, Currency target) {
        if (source == Currency.USD && target == Currency.EUR) {
            return new BigDecimal("0.92");
        }
        if (source == Currency.EUR && target == Currency.USD) {
            return new BigDecimal("1.08");
        }
        return new BigDecimal("1.5");
    }

    @Override
    public synchronized Ports.Quote createQuote(Currency source, Currency target, long sourceMinor) {
        if (down) {
            throw new StepFailure.Transient("fx unavailable", null);
        }
        long targetMinor = BigDecimal.valueOf(sourceMinor, source.scale()).multiply(rate(source, target))
                .setScale(target.scale(), RoundingMode.HALF_EVEN).movePointRight(target.scale()).longValueExact();
        Ports.Quote quote = new Ports.Quote(UUID.randomUUID().toString(), targetMinor, clock.instant().plus(ttl));
        quotes.put(quote.id(), quote);
        created++;
        return quote;
    }

    @Override
    public synchronized Ports.Quote getQuote(String quoteId) {
        if (down) {
            throw new StepFailure.Transient("fx unavailable", null);
        }
        Ports.Quote quote = quotes.get(quoteId);
        if (quote == null || !clock.instant().isBefore(quote.expiresAt())) {
            throw new StepFailure.QuoteExpired("quote " + quoteId + " expired");
        }
        return quote;
    }
}
