package io.ledgerline.payments.adapter.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.payments.saga.Ports;
import io.ledgerline.payments.saga.StepFailure;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class LedgerHttpClientTest {

    private MockRestServiceServer server;
    private LedgerHttpClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ledger");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new LedgerHttpClient(builder.build());
    }

    @Test
    void placeHoldSendsKeyAndDecimalAmountAndReturnsTheHoldId() {
        UUID account = UUID.randomUUID();
        UUID hold = UUID.randomUUID();
        server.expect(requestTo("http://ledger/v1/holds"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "pay-1:hold"))
                .andExpect(jsonPath("$.account").value(account.toString()))
                .andExpect(jsonPath("$.amount.value").value("12.34"))
                .andExpect(jsonPath("$.amount.currency").value("USD"))
                .andExpect(jsonPath("$.ttlSeconds").value(30))
                .andRespond(withSuccess("{\"holdId\":\"" + hold + "\"}", MediaType.APPLICATION_JSON));

        assertThat(client.placeHold("pay-1:hold", account, 1234, Currency.USD, Duration.ofSeconds(30))).isEqualTo(hold);
        server.verify();
    }

    @Test
    void zeroScaleCurrencyIsSentWithoutADecimalPoint() {
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        server.expect(requestTo("http://ledger/v1/entries"))
                .andExpect(jsonPath("$.legs[0].side").value("DEBIT"))
                .andExpect(jsonPath("$.legs[0].amount.value").value("500"))
                .andExpect(jsonPath("$.legs[1].side").value("CREDIT"))
                .andExpect(jsonPath("$.legs[1].amount.currency").value("JPY"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.post("pay-1:post", List.of(
                new Ports.Leg(from, true, 500, Currency.JPY),
                new Ports.Leg(to, false, 500, Currency.JPY)), "fx leg");
        server.verify();
    }

    @Test
    void problemResponseBecomesPermanentWithTheLedgerErrorCode() {
        server.expect(requestTo("http://ledger/v1/holds"))
                .andRespond(withRawStatus(422).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"code\":\"insufficient_funds\",\"detail\":\"available 1.00 < 12.34\"}"));

        assertThatThrownBy(() -> client.placeHold("k", UUID.randomUUID(), 1234, Currency.USD, Duration.ofSeconds(30)))
                .isInstanceOfSatisfying(StepFailure.Permanent.class,
                        e -> assertThat(e.code()).isEqualTo("insufficient_funds"))
                .hasMessage("available 1.00 < 12.34");
    }

    @Test
    void clientErrorWithoutAProblemBodyFallsBackToTheHttpStatusCode() {
        server.expect(requestTo("http://ledger/v1/holds"))
                .andRespond(withStatus(HttpStatus.CONFLICT));

        assertThatThrownBy(() -> client.placeHold("k", UUID.randomUUID(), 1, Currency.EUR, Duration.ofSeconds(5)))
                .isInstanceOfSatisfying(StepFailure.Permanent.class, e -> assertThat(e.code()).isEqualTo("http_409"));
    }

    @Test
    void serverErrorIsTransientSoTheStepIsRetried() {
        UUID hold = UUID.randomUUID();
        server.expect(requestTo("http://ledger/v1/holds/" + hold + "/capture"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.captureHold("k", hold, UUID.randomUUID(), 100, Currency.GBP))
                .isInstanceOf(StepFailure.Transient.class)
                .hasMessageContaining("503");
    }

    @Test
    void clearingAccountTreatsAlreadyExistsAsSuccessAndIsCreatedOncePerCurrency() {
        server.expect(requestTo("http://ledger/v1/accounts"))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.ownerRef").value("fx-clearing-EUR"))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"code\":\"account_already_exists\",\"detail\":\"exists\"}"));

        UUID first = client.clearingAccount(Currency.EUR);
        UUID second = client.clearingAccount(Currency.EUR);

        assertThat(second).isEqualTo(first);
        assertThat(first).isEqualTo(UUID.nameUUIDFromBytes("ledgerline:fx-clearing:EUR".getBytes(StandardCharsets.UTF_8)));
        server.verify();
    }
}
