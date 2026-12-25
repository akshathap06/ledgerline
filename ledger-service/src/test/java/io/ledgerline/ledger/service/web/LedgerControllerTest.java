package io.ledgerline.ledger.service.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.ledger.adapter.memory.InMemoryLedgerStore;
import io.ledgerline.ledger.application.LedgerService;
import io.ledgerline.ledger.service.web.ApiModels.AccountView;
import io.ledgerline.ledger.service.web.ApiModels.Amount;
import io.ledgerline.ledger.service.web.ApiModels.OpenAccountRequest;
import io.ledgerline.ledger.service.web.ApiModels.PostedView;
import io.ledgerline.ledger.service.web.ApiModels.TransferRequest;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

/**
 * Request defaults, validation and idempotent replay in {@link LedgerController}, against a real
 * {@link LedgerService} over the in-memory store. The audit endpoint is not exercised, so the
 * {@code JdbcClient} is left null.
 */
class LedgerControllerTest {

    private final LedgerController controller = new LedgerController(
            new LedgerService(new InMemoryLedgerStore(), Clock.systemUTC()), null, UUID::randomUUID);

    @Test
    void openAccountDefaultsToANonNegativeLiabilityWallet() {
        ResponseEntity<AccountView> response = controller.openAccount(
                new OpenAccountRequest(null, "alice", "USD", null, null, null));

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        AccountView view = response.getBody();
        assertThat(view.kind()).isEqualTo("LIABILITY");
        assertThat(view.policy()).isEqualTo("NON_NEGATIVE");
        assertThat(view.status()).isEqualTo("OPEN");
        assertThat(UUID.fromString(view.id())).isNotNull();
    }

    @Test
    void openAccountRejectsMissingFieldsAndUnknownPolicies() {
        assertThatThrownBy(() -> controller.openAccount(new OpenAccountRequest(null, " ", "USD", null, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("ownerRef is required");
        assertThatThrownBy(() -> controller.openAccount(new OpenAccountRequest(null, "alice", null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("currency is required");
        assertThatThrownBy(() -> controller.openAccount(new OpenAccountRequest(null, "alice", "USD", null, "OVERDRAFT", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("overdraftLimit is required");
        assertThatThrownBy(() -> controller.openAccount(new OpenAccountRequest(null, "alice", "USD", null, "CREDIT", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("unknown policy CREDIT");
    }

    @Test
    void retriedTransferReplaysWithTheSameEntryAndAHeader() {
        String bank = open("bank", "ASSET", "UNBOUNDED");
        String alice = open("alice", null, null);
        TransferRequest req = new TransferRequest(bank, alice, new Amount("100.00", "USD"), "fund");

        ResponseEntity<PostedView> first = controller.transfer(Optional.of("client-a"), "fund-1", req);
        ResponseEntity<PostedView> retry = controller.transfer(Optional.of("client-a"), "fund-1", req);

        assertThat(first.getStatusCode().value()).isEqualTo(201);
        assertThat(first.getHeaders().containsHeader("Idempotent-Replayed")).isFalse();
        assertThat(retry.getStatusCode().value()).isEqualTo(200);
        assertThat(retry.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(retry.getBody().entryId()).isEqualTo(first.getBody().entryId());
        assertThat(controller.balance(alice).posted().value()).isEqualTo("100.00");
    }

    @Test
    void blankClientIdSharesTheAnonymousKeySpace() {
        String bank = open("bank", "ASSET", "UNBOUNDED");
        String alice = open("alice", null, null);
        TransferRequest req = new TransferRequest(bank, alice, new Amount("5.00", "USD"), null);

        ResponseEntity<PostedView> blank = controller.transfer(Optional.of("  "), "k", req);
        ResponseEntity<PostedView> absent = controller.transfer(Optional.empty(), "k", req);

        assertThat(absent.getStatusCode().value()).isEqualTo(200);
        assertThat(absent.getBody().entryId()).isEqualTo(blank.getBody().entryId());
    }

    @Test
    void malformedHoldIdIsRejectedBeforeReachingTheLedger() {
        assertThatThrownBy(() -> controller.voidHold("not-a-uuid"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private String open(String owner, String kind, String policy) {
        return controller.openAccount(new OpenAccountRequest(null, owner, "USD", kind, policy, null)).getBody().id();
    }
}
