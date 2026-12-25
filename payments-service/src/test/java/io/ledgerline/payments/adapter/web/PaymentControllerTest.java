package io.ledgerline.payments.adapter.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.ledgerline.payments.adapter.web.PaymentController.Amount;
import io.ledgerline.payments.adapter.web.PaymentController.PaymentRequest;
import io.ledgerline.payments.saga.Payments;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

/**
 * Request validation and error mapping in {@link PaymentController}. Every case here is rejected
 * before the controller touches its collaborators, so they are left null.
 */
class PaymentControllerTest {

    private final PaymentController controller = new PaymentController(null, null, null);
    private final String payer = UUID.randomUUID().toString();
    private final String payee = UUID.randomUUID().toString();

    @Test
    void missingPayerPayeeOrAmountIsRejected() {
        Amount ten = new Amount("10.00", "USD");
        for (PaymentRequest req : new PaymentRequest[] {
                new PaymentRequest(null, payee, ten, null),
                new PaymentRequest(payer, null, ten, null),
                new PaymentRequest(payer, payee, null, null)}) {
            assertThatThrownBy(() -> controller.pay(Optional.empty(), "k1", req))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("required");
        }
    }

    @Test
    void amountWithMoreDecimalsThanTheCurrencyAllowsIsRejected() {
        assertThatThrownBy(() -> controller.pay(Optional.empty(), "k1",
                new PaymentRequest(payer, payee, new Amount("1.234", "USD"), null)))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> controller.pay(Optional.empty(), "k1",
                new PaymentRequest(payer, payee, new Amount("100.5", "JPY"), null)))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void unknownSourceOrTargetCurrencyIsRejected() {
        assertThatThrownBy(() -> controller.pay(Optional.empty(), "k1",
                new PaymentRequest(payer, payee, new Amount("1.00", "XYZ"), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.pay(Optional.empty(), "k1",
                new PaymentRequest(payer, payee, new Amount("1.00", "USD"), "usd")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void invalidRequestsMapTo400WithACode() {
        ProblemDetail problem = controller.invalid(new IllegalArgumentException("payer, payee and amount are required"));

        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getTitle()).isEqualTo("invalid_request");
        assertThat(problem.getDetail()).isEqualTo("payer, payee and amount are required");
        assertThat(problem.getProperties()).containsEntry("code", "invalid_request");
    }

    @Test
    void idempotencyConflictMapsTo422() {
        ProblemDetail problem = controller.conflict(new Payments.IdempotencyConflict("k1"));

        assertThat(problem.getStatus()).isEqualTo(422);
        assertThat(problem.getTitle()).isEqualTo("idempotency_conflict");
        assertThat(problem.getDetail()).contains("k1");
        assertThat(problem.getProperties()).containsEntry("code", "idempotency_conflict");
    }
}
