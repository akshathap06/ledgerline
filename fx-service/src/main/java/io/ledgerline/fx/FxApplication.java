package io.ledgerline.fx;

import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@SpringBootApplication
@EnableScheduling
public class FxApplication {

    public static void main(String[] args) {
        SpringApplication.run(FxApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    RateBook rateBook(@Value("${ledgerline.fx.volatility:0.0004}") double volatility) {
        return new RateBook(volatility);
    }

    @Bean
    QuoteBook quoteBook(RateBook rates, Clock clock,
                        @Value("${ledgerline.fx.quote-ttl:30s}") Duration ttl,
                        @Value("${ledgerline.fx.spread-bps:25}") int spreadBps) {
        return new QuoteBook(rates, clock, ttl, spreadBps);
    }

    @Bean
    MarketTicker marketTicker(RateBook rates, QuoteBook quotes) {
        return new MarketTicker(rates, quotes);
    }

    /** Moves the simulated market once a second and evicts stale quotes. */
    static final class MarketTicker {
        private final RateBook rates;
        private final QuoteBook quotes;

        MarketTicker(RateBook rates, QuoteBook quotes) {
            this.rates = rates;
            this.quotes = quotes;
        }

        @Scheduled(fixedRate = 1000)
        void tick() {
            rates.tick();
            quotes.evictExpired();
        }
    }
}
