package io.ledgerline.fx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.testing.MutableClock;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class QuoteBookTest {

    private final MutableClock clock = MutableClock.startingAt("2026-12-08T10:00:00Z");
    private final QuoteBook book = new QuoteBook(new RateBook(0), clock, Duration.ofSeconds(30), 0);

    @Test
    void convertsAcrossCurrencyScalesWithSingleHalfEvenRounding() {
        // 10.00 USD at 151.20 JPY/USD = 1512 JPY (JPY has no minor unit)
        assertThat(QuoteBook.convert(1000, Currency.USD, Currency.JPY, new BigDecimal("151.20"))).isEqualTo(1512);
        // 1000 JPY at 0.0066137566 USD/JPY = 6.6137566 USD -> 6.61 USD
        assertThat(QuoteBook.convert(1000, Currency.JPY, Currency.USD, new BigDecimal("0.0066137566"))).isEqualTo(661);
        // Banker's rounding: 0.125 -> 0.12, 0.135 -> 0.14
        assertThat(QuoteBook.convert(125, Currency.USD, Currency.EUR, new BigDecimal("0.001"))).isEqualTo(0);
        assertThat(QuoteBook.convert(12500, Currency.USD, Currency.EUR, new BigDecimal("0.01"))).isEqualTo(125);
        assertThat(QuoteBook.convert(1, Currency.USD, Currency.EUR, new BigDecimal("12.5"))).isEqualTo(12);
        assertThat(QuoteBook.convert(1, Currency.USD, Currency.EUR, new BigDecimal("13.5"))).isEqualTo(14);
    }

    @Test
    void quoteLocksRateAndAmountUntilExpiry() {
        QuoteBook.Quote quote = book.create(Currency.USD, Currency.EUR, 100_00);
        assertThat(quote.targetMinor()).isEqualTo(92_10);
        assertThat(book.find(quote.id())).isInstanceOf(QuoteBook.Lookup.Found.class);

        clock.advance(Duration.ofSeconds(30));
        assertThat(book.find(quote.id())).isInstanceOf(QuoteBook.Lookup.Expired.class);
    }

    @Test
    void quoteIsStillLiveOneNanosecondBeforeExpiry() {
        QuoteBook.Quote quote = book.create(Currency.USD, Currency.EUR, 100_00);

        clock.advance(Duration.ofSeconds(30).minusNanos(1));
        assertThat(book.find(quote.id())).isInstanceOf(QuoteBook.Lookup.Found.class);

        // expiresAt is exclusive: at that exact instant the quote can no longer be used
        clock.advance(Duration.ofNanos(1));
        assertThat(book.find(quote.id())).isInstanceOf(QuoteBook.Lookup.Expired.class);
    }

    @Test
    void spreadIsTakenBelowMid() {
        QuoteBook withSpread = new QuoteBook(new RateBook(0), clock, Duration.ofSeconds(30), 25);
        QuoteBook.Quote quote = withSpread.create(Currency.USD, Currency.EUR, 100_00);
        assertThat(quote.targetMinor()).isLessThan(92_10).isGreaterThan(91_80);
    }

    @Test
    void refusesNonsense() {
        assertThatThrownBy(() -> book.create(Currency.USD, Currency.USD, 100)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> book.create(Currency.USD, Currency.EUR, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(book.find("nope")).isInstanceOf(QuoteBook.Lookup.Unknown.class);
    }

    @Test
    void refusesAmountsThatRoundToZeroInTheTargetCurrency() {
        // INR -> JPY mid is 151.20 / 84.150 = 1.79679144 yen per rupee (rate kept at 8 decimals)
        assertThatThrownBy(() -> book.create(Currency.INR, Currency.JPY, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("positive");
        // 0.27 INR is 0.485 JPY, which rounds half-even to 0 yen: nothing to pay out
        assertThatThrownBy(() -> book.create(Currency.INR, Currency.JPY, 27))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too small");

        // 0.28 INR is 0.503 JPY, the smallest amount that converts to a whole yen
        QuoteBook.Quote quote = book.create(Currency.INR, Currency.JPY, 28);
        assertThat(quote.targetMinor()).isEqualTo(1);
        assertThat(quote.rate()).isEqualByComparingTo("1.79679144");
        assertThat(quote.rate().scale()).isEqualTo(8);
        assertThat(quote.expiresAt()).isEqualTo(clock.instant().plusSeconds(30));
    }

    @Test
    void evictsLongExpiredQuotes() {
        book.create(Currency.USD, Currency.GBP, 500);
        clock.advance(Duration.ofMinutes(2));
        assertThat(book.evictExpired()).isEqualTo(1);
    }

    @Test
    void keepsExpiredQuotesForAOneMinuteGracePeriod() {
        QuoteBook.Quote quote = book.create(Currency.USD, Currency.GBP, 500);

        // Expired at +30s; still reportable as Expired (not Unknown) until a full minute later
        clock.advance(Duration.ofSeconds(90));
        assertThat(book.evictExpired()).isZero();
        assertThat(book.find(quote.id())).isInstanceOf(QuoteBook.Lookup.Expired.class);

        clock.advance(Duration.ofNanos(1));
        assertThat(book.evictExpired()).isEqualTo(1);
        assertThat(book.find(quote.id())).isInstanceOf(QuoteBook.Lookup.Unknown.class);
    }
}
