package io.ledgerline.ledger.service.web;

import io.ledgerline.ledger.application.Results;
import io.ledgerline.ledger.domain.Account;
import io.ledgerline.ledger.domain.BalancePolicy;
import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Money;
import java.util.List;

/**
 * JSON request and response bodies. Amounts travel as decimal strings ("12.34") plus a
 * currency code, never as JSON numbers, which many clients parse as binary floating point.
 */
final class ApiModels {

    private ApiModels() {}

    record OpenAccountRequest(String id, String ownerRef, String currency, String kind, String policy, String overdraftLimit) {}

    record AccountView(String id, String ownerRef, String currency, String kind, String policy, String status) {
        static AccountView of(Account a) {
            String policy = switch (a.policy()) {
                case BalancePolicy.NonNegative n -> "NON_NEGATIVE";
                case BalancePolicy.Overdraft o -> "OVERDRAFT";
                case BalancePolicy.Unbounded u -> "UNBOUNDED";
            };
            return new AccountView(a.id().toString(), a.ownerRef(), a.currency().name(), a.kind().name(), policy, a.status().name());
        }
    }

    record Amount(String value, String currency) {
        static Amount of(Money money) {
            return new Amount(money.toDecimal().toPlainString(), money.currency().name());
        }

        Money toMoney() {
            if (value == null || currency == null) {
                throw new IllegalArgumentException("amount needs a value and a currency");
            }
            return Money.of(value, Currency.valueOf(currency));
        }
    }

    record TransferRequest(String from, String to, Amount amount, String description) {}

    record LegRequest(String account, String side, Amount amount) {}

    record EntryRequest(List<LegRequest> legs, String description) {}

    record PostedView(String entryId, boolean replayed) {
        static PostedView of(Results.Posted posted) {
            return new PostedView(posted.entryId().toString(), posted.replayed());
        }
    }

    record HoldRequest(String account, Amount amount, Long ttlSeconds) {}

    record HoldView(String holdId, boolean replayed) {}

    record CaptureRequest(String destination, Amount amount) {}

    record BalanceView(String account, Amount posted, Amount held, Amount available) {
        static BalanceView of(Results.Balance b) {
            return new BalanceView(b.account().toString(), Amount.of(b.posted()), Amount.of(b.held()), Amount.of(b.available()));
        }
    }

    record TrialBalanceRow(String currency, long totalDebits, long totalCredits, long net) {}

    record DriftRow(String account, long cached, long fromPostings) {}

    record AuditView(boolean balanced, List<TrialBalanceRow> trialBalance, List<DriftRow> drift) {}
}
