package io.ledgerline.payments.adapter.ledger;

import io.ledgerline.ledger.domain.Currency;
import io.ledgerline.payments.saga.Ports;
import io.ledgerline.payments.saga.StepFailure;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The saga's ledger port, over the ledger service's HTTP API.
 *
 * <p>Failure classification is what makes the saga safe: a 4xx problem response is the ledger
 * refusing for a business reason ({@link StepFailure.Permanent}, carrying the ledger's error
 * code); a 5xx, timeout or connection error is {@link StepFailure.Transient} and the step is
 * retried with the same idempotency key, which is harmless even if the first call committed.
 */
public final class LedgerHttpClient implements Ports.Ledger {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RestClient http;
    private final Map<Currency, UUID> clearing = new ConcurrentHashMap<>();

    public LedgerHttpClient(RestClient http) {
        this.http = http;
    }

    @Override
    public UUID placeHold(String key, UUID account, long minor, Currency currency, Duration ttl) {
        JsonNode body = call("POST", "/v1/holds", key, Map.of(
                "account", account.toString(), "amount", amount(minor, currency), "ttlSeconds", ttl.toSeconds()));
        return UUID.fromString(body.get("holdId").asString());
    }

    @Override
    public void captureHold(String key, UUID hold, UUID destination, long minor, Currency currency) {
        call("POST", "/v1/holds/" + hold + "/capture", key, Map.of(
                "destination", destination.toString(), "amount", amount(minor, currency)));
    }

    @Override
    public void post(String key, List<Ports.Leg> legs, String description) {
        call("POST", "/v1/entries", key, Map.of(
                "legs", legs.stream().map(l -> Map.of(
                        "account", l.account().toString(),
                        "side", l.debit() ? "DEBIT" : "CREDIT",
                        "amount", amount(l.minor(), l.currency()))).toList(),
                "description", description));
    }

    @Override
    public void voidHold(UUID hold) {
        call("POST", "/v1/holds/" + hold + "/void", null, null);
    }

    /**
     * Clearing accounts have deterministic ids, so every instance of this service (and every
     * restart) agrees on them. The first use creates the account; "already exists" is success.
     */
    @Override
    public UUID clearingAccount(Currency currency) {
        return clearing.computeIfAbsent(currency, c -> {
            UUID id = UUID.nameUUIDFromBytes(("ledgerline:fx-clearing:" + c).getBytes(StandardCharsets.UTF_8));
            try {
                call("POST", "/v1/accounts", null, Map.of(
                        "id", id.toString(), "ownerRef", "fx-clearing-" + c, "currency", c.name(), "kind", "ASSET", "policy", "UNBOUNDED"));
            } catch (StepFailure.Permanent e) {
                if (!"account_already_exists".equals(e.code())) {
                    throw e;
                }
            }
            return id;
        });
    }

    private static Map<String, String> amount(long minor, Currency currency) {
        return Map.of("value", BigDecimal.valueOf(minor, currency.scale()).toPlainString(), "currency", currency.name());
    }

    private JsonNode call(String method, String path, String idempotencyKey, Object body) {
        try {
            RestClient.RequestBodySpec request = http.method(org.springframework.http.HttpMethod.valueOf(method)).uri(path)
                    .contentType(MediaType.APPLICATION_JSON);
            if (idempotencyKey != null) {
                request = request.header("Idempotency-Key", idempotencyKey);
            }
            if (body != null) {
                request = request.body(JSON.writeValueAsString(body));
            }
            return request.exchange((req, res) -> {
                int status = res.getStatusCode().value();
                String text = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
                JsonNode json = text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text);
                if (status >= 500) {
                    throw new StepFailure.Transient("ledger returned " + status + " for " + method + " " + path, null);
                }
                if (status >= 400) {
                    String code = json.has("code") ? json.get("code").asString() : "http_" + status;
                    String detail = json.has("detail") ? json.get("detail").asString() : text;
                    throw new StepFailure.Permanent(code, detail);
                }
                return json;
            });
        } catch (ResourceAccessException e) {
            throw new StepFailure.Transient("ledger unreachable: " + e.getMessage(), e);
        } catch (StepFailure e) {
            throw e;
        } catch (RuntimeException e) {
            if (e.getCause() instanceof StepFailure failure) {
                throw failure;
            }
            if (e.getCause() instanceof IOException io) {
                throw new StepFailure.Transient("ledger I/O error: " + io.getMessage(), io);
            }
            throw e;
        }
    }
}
