package io.ledgerline.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** End-to-end over HTTP against a real Postgres. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresContainerConfig.class)
class LedgerApiIT {

    record Response(int status, JsonNode body, HttpHeaders headers) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    Environment env;

    @Autowired
    JdbcClient jdbc;

    RestClient http;

    @BeforeEach
    void client() {
        http = RestClient.builder().baseUrl("http://localhost:" + env.getProperty("local.server.port")).build();
    }

    private Response send(String method, String path, String key, Object body) {
        RestClient.RequestBodySpec spec = http.method(org.springframework.http.HttpMethod.valueOf(method)).uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Client-Id", "api-test");
        if (key != null) {
            spec = spec.header("Idempotency-Key", key);
        }
        if (body != null) {
            spec = spec.body(JSON.writeValueAsString(body));
        }
        return spec.exchange((req, res) -> {
            String text = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
            return new Response(res.getStatusCode().value(), text.isBlank() ? null : JSON.readTree(text), res.getHeaders());
        });
    }

    private String openAccount(String owner, String kind, String policy) {
        Response r = send("POST", "/v1/accounts", null, Map.of("ownerRef", owner, "currency", "USD", "kind", kind, "policy", policy));
        assertThat(r.status()).isEqualTo(201);
        return r.body().get("id").asString();
    }

    private static Map<String, Object> transfer(String from, String to, String amount) {
        return Map.of("from", from, "to", to, "amount", Map.of("value", amount, "currency", "USD"), "description", "api test");
    }

    @Test
    void transferRetryAndRefusals() {
        String bank = openAccount("bank", "ASSET", "UNBOUNDED");
        String alice = openAccount("alice", "LIABILITY", "NON_NEGATIVE");
        String bob = openAccount("bob", "LIABILITY", "NON_NEGATIVE");

        assertThat(send("POST", "/v1/transfers", "fund-alice", transfer(bank, alice, "100.00")).status()).isEqualTo(201);

        Response first = send("POST", "/v1/transfers", "pay-1", transfer(alice, bob, "25.50"));
        Response retry = send("POST", "/v1/transfers", "pay-1", transfer(alice, bob, "25.50"));
        assertThat(first.status()).isEqualTo(201);
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.headers().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(retry.body().get("entryId").asString()).isEqualTo(first.body().get("entryId").asString());

        Response conflict = send("POST", "/v1/transfers", "pay-1", transfer(alice, bob, "30.00"));
        assertThat(conflict.status()).isEqualTo(422);
        assertThat(conflict.body().get("code").asString()).isEqualTo("idempotency_conflict");

        Response broke = send("POST", "/v1/transfers", "pay-2", transfer(alice, bob, "1000.00"));
        assertThat(broke.status()).isEqualTo(422);
        assertThat(broke.body().get("code").asString()).isEqualTo("insufficient_funds");

        Response noKey = send("POST", "/v1/transfers", null, transfer(alice, bob, "1.00"));
        assertThat(noKey.status()).isEqualTo(400);

        Response balance = send("GET", "/v1/accounts/" + alice + "/balance", null, null);
        assertThat(balance.body().get("available").get("value").asString()).isEqualTo("74.50");

        Response audit = send("GET", "/v1/audit", null, null);
        assertThat(audit.body().get("balanced").asBoolean()).isTrue();
    }

    @Test
    void everyCommittedEntryHasExactlyOneOutboxEvent() {
        String bank = openAccount("bank2", "ASSET", "UNBOUNDED");
        String carol = openAccount("carol", "LIABILITY", "NON_NEGATIVE");
        long entriesBefore = jdbc.sql("select count(*) from journal_entries").query(Long.class).single();
        long eventsBefore = jdbc.sql("select count(*) from outbox where type = 'EntryPosted'").query(Long.class).single();

        send("POST", "/v1/transfers", "o-1", transfer(bank, carol, "5.00"));
        send("POST", "/v1/transfers", "o-1", transfer(bank, carol, "5.00")); // replay: no new event
        send("POST", "/v1/transfers", "o-2", transfer(carol, bank, "9.00")); // refused: no event

        long entries = jdbc.sql("select count(*) from journal_entries").query(Long.class).single() - entriesBefore;
        long events = jdbc.sql("select count(*) from outbox where type = 'EntryPosted'").query(Long.class).single() - eventsBefore;
        assertThat(entries).isEqualTo(1);
        assertThat(events).isEqualTo(1);

        String payload = jdbc.sql("select payload::text from outbox where type = 'EntryPosted' order by created_at desc limit 1")
                .query(String.class).single();
        JsonNode event = JSON.readTree(payload);
        assertThat(event.get("postings")).hasSize(2);
        assertThat(event.get("postings").get(0).get("amountMinor").asLong()).isEqualTo(500);
    }
}
