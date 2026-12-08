package io.ledgerline.fx;

import io.ledgerline.ledger.domain.Currency;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Simulated market: a mid rate for every currency against USD, drifting by a small random walk.
 * A real deployment would replace this class with a feed from a liquidity provider; nothing
 * else in the service would change.
 */
public final class RateBook {

    private static final MathContext MC = MathContext.DECIMAL64;

    /** Units of each currency per 1 USD, roughly where markets were in late 2026. */
    private static final Map<Currency, BigDecimal> SEED = Map.of(
            Currency.USD, new BigDecimal("1"),
            Currency.EUR, new BigDecimal("0.9210"),
            Currency.GBP, new BigDecimal("0.7840"),
            Currency.CAD, new BigDecimal("1.3820"),
            Currency.INR, new BigDecimal("84.150"),
            Currency.JPY, new BigDecimal("151.20"));

    private final Map<Currency, BigDecimal> perUsd = new EnumMap<>(SEED);
    private final double volatility;

    /** @param volatility standard deviation of each tick's relative move; 0 freezes rates. */
    public RateBook(double volatility) {
        this.volatility = volatility;
    }

    /** Units of {@code target} per one unit of {@code source}. */
    public synchronized BigDecimal mid(Currency source, Currency target) {
        return perUsd.get(target).divide(perUsd.get(source), MC);
    }

    /** One step of the random walk; USD stays the anchor at exactly 1. */
    public synchronized void tick() {
        if (volatility == 0) {
            return;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        perUsd.replaceAll((currency, rate) -> {
            if (currency == Currency.USD) {
                return rate;
            }
            double move = random.nextGaussian() * volatility;
            BigDecimal next = rate.multiply(BigDecimal.valueOf(1 + move), MC);
            // Mean-revert toward the seed so a long demo run cannot wander off to absurd rates.
            BigDecimal seed = SEED.get(currency);
            return next.add(seed.subtract(next).multiply(new BigDecimal("0.01"), MC), MC);
        });
    }
}
