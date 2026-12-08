package io.ledgerline.reconciler;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StoreQueryParameters;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.QueryableStoreTypes;
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exposes the stream-side view of the books and compares it with the ledger's own audit. The two
 * are computed independently (one from Postgres, one from Kafka), so agreement is evidence that
 * the outbox delivered every entry exactly once in effect.
 */
@RestController
class ReconciliationController {

    record CurrencyTotals(long debits, long credits, long net) {}

    record Report(String streamState, long entries, long duplicatesDropped, long anomalies, Map<String, CurrencyTotals> currencies) {}

    record Comparison(boolean matches, Report stream, JsonNode ledger, List<String> differences) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StreamsBuilderFactoryBean streams;
    private final RestClient ledger;

    ReconciliationController(StreamsBuilderFactoryBean streams, MeterRegistry meters,
                             @Value("${ledgerline.ledger.base-url:http://localhost:8081}") String ledgerUrl) {
        this.streams = streams;
        this.ledger = RestClient.builder().baseUrl(ledgerUrl).build();
        Gauge.builder("ledgerline.reconciler.anomalies", () -> report().map(Report::anomalies).orElse(0L))
                .description("Journal entries seen on the stream that did not balance").register(meters);
        Gauge.builder("ledgerline.reconciler.duplicates", () -> report().map(Report::duplicatesDropped).orElse(0L))
                .description("Redelivered outbox events dropped by entry-id dedup").register(meters);
    }

    @GetMapping("/v1/reconciliation")
    ResponseEntity<Report> reconciliation() {
        return report().map(ResponseEntity::ok).orElse(ResponseEntity.status(503).build());
    }

    @GetMapping("/v1/reconciliation/compare")
    ResponseEntity<Comparison> compare() {
        Optional<Report> stream = report();
        if (stream.isEmpty()) {
            return ResponseEntity.status(503).build();
        }
        JsonNode audit = JSON.readTree(ledger.get().uri("/v1/audit").retrieve().body(String.class));
        List<String> differences = new java.util.ArrayList<>();
        for (JsonNode row : audit.path("trialBalance")) {
            String currency = row.path("currency").asString();
            CurrencyTotals mine = stream.get().currencies().getOrDefault(currency, new CurrencyTotals(0, 0, 0));
            if (mine.debits() != row.path("totalDebits").asLong() || mine.credits() != row.path("totalCredits").asLong()) {
                differences.add("%s: ledger %d/%d vs stream %d/%d".formatted(currency,
                        row.path("totalDebits").asLong(), row.path("totalCredits").asLong(), mine.debits(), mine.credits()));
            }
        }
        boolean matches = differences.isEmpty() && stream.get().anomalies() == 0 && audit.path("balanced").asBoolean();
        return ResponseEntity.ok(new Comparison(matches, stream.get(), audit, differences));
    }

    private Optional<Report> report() {
        KafkaStreams kafkaStreams = streams.getKafkaStreams();
        if (kafkaStreams == null || kafkaStreams.state() != KafkaStreams.State.RUNNING) {
            return Optional.empty();
        }
        ReadOnlyKeyValueStore<String, Long> totals = kafkaStreams.store(
                StoreQueryParameters.fromNameAndType(ReconcilerTopology.TOTALS_STORE, QueryableStoreTypes.keyValueStore()));
        ReadOnlyKeyValueStore<String, Long> meta = kafkaStreams.store(
                StoreQueryParameters.fromNameAndType(ReconcilerTopology.META_STORE, QueryableStoreTypes.keyValueStore()));

        // Stores are sharded by input partition: one shard per stream task. A key such as
        // "USD:debits" exists once per shard, so totals are summed across every shard.
        Map<String, Long> totalsByKey = sumAcrossShards(totals);
        Map<String, Long> metaByKey = sumAcrossShards(meta);

        Map<String, long[]> raw = new TreeMap<>();
        totalsByKey.forEach((key, value) -> {
            String[] parts = key.split(":");
            raw.computeIfAbsent(parts[0], c -> new long[2])["debits".equals(parts[1]) ? 0 : 1] += value;
        });
        Map<String, CurrencyTotals> currencies = new TreeMap<>();
        raw.forEach((c, dc) -> currencies.put(c, new CurrencyTotals(dc[0], dc[1], dc[0] - dc[1])));
        return Optional.of(new Report(kafkaStreams.state().name(), metaByKey.getOrDefault("entries", 0L),
                metaByKey.getOrDefault("duplicates", 0L), metaByKey.getOrDefault("anomalies", 0L), currencies));
    }

    private static Map<String, Long> sumAcrossShards(ReadOnlyKeyValueStore<String, Long> store) {
        Map<String, Long> sums = new TreeMap<>();
        try (KeyValueIterator<String, Long> it = store.all()) {
            while (it.hasNext()) {
                KeyValue<String, Long> kv = it.next();
                sums.merge(kv.key, kv.value, Long::sum);
            }
        }
        return sums;
    }
}
