package io.ledgerline.payments.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.ledger.domain.Money;
import io.ledgerline.payments.saga.FxFake;
import io.ledgerline.payments.saga.LedgerFake;
import io.ledgerline.payments.saga.Ports;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The payments service over HTTP with its real Postgres store. The ledger and FX ports are
 * replaced by the in-process ledger core and a fixed-rate FX fake, so this test covers the
 * service's own wiring, persistence and API; the cross-service path is covered by the
 * end-to-end suite that runs the full Docker Compose stack.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"ledgerline.saga.worker.poll-interval=100ms", "spring.grpc.client.channel.fx.target=static://localhost:1"})
@Import(PaymentsApiIT.Fakes.class)
class PaymentsApiIT {

    @TestConfiguration(proxyBeanMethods = false)
    static class Fakes {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17-alpine");
        }

        @Bean
        LedgerFake ledgerFake() {
            return new LedgerFake(Clock.systemUTC());
        }

        @Bean
        FxFake fxFake() {
            return new FxFake(Clock.systemUTC(), Duration.ofSeconds(30));
        }

        @Bean
        @Primary
        Ports.Ledger ledgerPortForTest(LedgerFake fake) {
            return fake;
        }

        @Bean
        @Primary
        Ports.Fx fxPortForTest(FxFake fake) {
            return fake;
        }
    }

    record Response(int status, JsonNode body) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    Environment env;

    @Autowired
    LedgerFake ledger;

    @Autowired
    FxFake fx;

    RestClient http;
    UUID alice;
    UUID bobEur;

    @BeforeEach
    void setUp() {
        http = RestClient.builder().baseUrl("http://localhost:" + env.getProperty("local.server.port")).build();
        alice = ledger.openWallet("alice-" + UUID.randomUUID(), Currency.USD, "300.00");
        bobEur = ledger.openWallet("bob-" + UUID.randomUUID(), Currency.EUR, null);
        fx.down = false;
    }

    private Response post(String key, Object body) {
        return http.post().uri("/v1/payments").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key).header("X-Client-Id", "it")
                .body(JSON.writeValueAsString(body))
                .exchange((req, res) -> new Response(res.getStatusCode().value(),
                        JSON.readTree(new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8))));
    }

    private JsonNode get(String id) {
        return JSON.readTree(http.get().uri("/v1/payments/" + id).retrieve().body(String.class));
    }

    private Map<String, Object> usdToEur(String amount) {
        return Map.of("payer", alice.toString(), "payee", bobEur.toString(),
                "amount", Map.of("value", amount, "currency", "USD"), "targetCurrency", "EUR");
    }

    @Test
    void crossCurrencyPaymentCompletesAndRecordsItsHistory() {
        Response r = post("it-1-" + UUID.randomUUID(), usdToEur("50.00"));

        assertThat(r.status()).isEqualTo(201);
        assertThat(r.body().get("state").asString()).isEqualTo("COMPLETED");
        assertThat(r.body().get("converted").get("value").asString()).isEqualTo("46.00");
        assertThat(r.body().get("history")).hasSize(4);
        assertThat(ledger.balance(bobEur)).isEqualTo(Money.of("46.00", Currency.EUR));
    }

    @Test
    void retryReturnsTheOriginalPayment() {
        String key = "it-2-" + UUID.randomUUID();
        Response first = post(key, usdToEur("10.00"));
        Response retry = post(key, usdToEur("10.00"));
        Response conflict = post(key, usdToEur("11.00"));

        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.body().get("id").asString()).isEqualTo(first.body().get("id").asString());
        assertThat(conflict.status()).isEqualTo(422);
        assertThat(ledger.balance(bobEur)).isEqualTo(Money.of("9.20", Currency.EUR));
    }

    @Test
    void backgroundWorkerFinishesPaymentsAfterAnOutage() throws Exception {
        fx.down = true;
        Response r = post("it-3-" + UUID.randomUUID(), usdToEur("20.00"));
        assertThat(r.status()).isEqualTo(202);
        assertThat(r.body().get("state").asString()).isEqualTo("HELD");

        fx.down = false;
        String id = r.body().get("id").asString();
        String state = "HELD";
        for (int i = 0; i < 100 && !state.equals("COMPLETED"); i++) {
            Thread.sleep(100);
            state = get(id).get("state").asString();
        }
        assertThat(state).isEqualTo("COMPLETED");
        assertThat(ledger.held(alice).isZero()).isTrue();
    }

    @Test
    void refusedPaymentReportsWhy() {
        Response r = post("it-4-" + UUID.randomUUID(), usdToEur("5000.00"));
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.body().get("state").asString()).isEqualTo("FAILED");
        assertThat(r.body().get("failure").asString()).isEqualTo("insufficient_funds");
    }
}
