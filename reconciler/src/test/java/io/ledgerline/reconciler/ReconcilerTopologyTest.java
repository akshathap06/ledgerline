package io.ledgerline.reconciler;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.util.Properties;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.state.KeyValueStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs the real topology against an in-memory driver: no broker, fully deterministic. */
class ReconcilerTopologyTest {

    TopologyTestDriver driver;
    TestInputTopic<String, String> entries;
    TestOutputTopic<String, String> anomalies;

    @BeforeEach
    void setUp() throws Exception {
        StreamsBuilder builder = new StreamsBuilder();
        ReconcilerTopology.build(builder);
        Properties props = new Properties();
        props.put(StreamsConfig.APPLICATION_ID_CONFIG, "reconciler-test");
        props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "unused:9092");
        props.put(StreamsConfig.STATE_DIR_CONFIG, Files.createTempDirectory("reconciler").toString());
        driver = new TopologyTestDriver(builder.build(), props);
        entries = driver.createInputTopic(ReconcilerTopology.ENTRIES_TOPIC, Serdes.String().serializer(), Serdes.String().serializer());
        anomalies = driver.createOutputTopic(ReconcilerTopology.ANOMALIES_TOPIC, Serdes.String().deserializer(), Serdes.String().deserializer());
    }

    @AfterEach
    void tearDown() {
        driver.close();
    }

    private static String entry(String id, String... postings) {
        return "{\"entryId\":\"" + id + "\",\"description\":\"t\",\"occurredAt\":\"2026-12-08T10:00:00Z\",\"postings\":["
                + String.join(",", postings) + "]}";
    }

    private static String posting(String account, String side, long amount, String currency) {
        return "{\"account\":\"" + account + "\",\"side\":\"" + side + "\",\"amountMinor\":" + amount + ",\"currency\":\"" + currency + "\"}";
    }

    private long store(String name, String key) {
        KeyValueStore<String, Long> store = driver.getKeyValueStore(name);
        Long v = store.get(key);
        return v == null ? 0 : v;
    }

    @Test
    void foldsBalancedEntriesIntoCurrencyTotalsAndAccountBalances() {
        entries.pipeInput("e1", entry("e1", posting("bank", "DEBIT", 1000, "USD"), posting("alice", "CREDIT", 1000, "USD")));
        entries.pipeInput("e2", entry("e2", posting("alice", "DEBIT", 250, "USD"), posting("bob", "CREDIT", 250, "USD")));

        assertThat(store(ReconcilerTopology.TOTALS_STORE, "USD:debits")).isEqualTo(1250);
        assertThat(store(ReconcilerTopology.TOTALS_STORE, "USD:credits")).isEqualTo(1250);
        assertThat(store(ReconcilerTopology.ACCOUNTS_STORE, "alice")).isEqualTo(-750); // debits minus credits
        assertThat(store(ReconcilerTopology.META_STORE, "entries")).isEqualTo(2);
        assertThat(anomalies.isEmpty()).isTrue();
    }

    @Test
    void redeliveredEventsAreCountedOnce() {
        String e = entry("e1", posting("bank", "DEBIT", 500, "EUR"), posting("carol", "CREDIT", 500, "EUR"));
        entries.pipeInput("e1", e);
        entries.pipeInput("e1", e); // Debezium replay after a connector restart
        entries.pipeInput("e1", e);

        assertThat(store(ReconcilerTopology.TOTALS_STORE, "EUR:debits")).isEqualTo(500);
        assertThat(store(ReconcilerTopology.META_STORE, "duplicates")).isEqualTo(2);
    }

    @Test
    void unbalancedEntryIsReportedAsAnAnomaly() {
        entries.pipeInput("bad", entry("bad", posting("x", "DEBIT", 100, "USD"), posting("y", "CREDIT", 99, "USD")));

        assertThat(anomalies.readValue()).contains("unbalanced").contains("off by 1");
        assertThat(store(ReconcilerTopology.META_STORE, "anomalies")).isEqualTo(1);
    }

    @Test
    void crossCurrencyEntryBalancesPerCurrency() {
        entries.pipeInput("fx", entry("fx",
                posting("payer", "DEBIT", 10000, "USD"), posting("usd-clearing", "CREDIT", 10000, "USD"),
                posting("eur-clearing", "DEBIT", 9200, "EUR"), posting("payee", "CREDIT", 9200, "EUR")));

        assertThat(anomalies.isEmpty()).isTrue();
        assertThat(store(ReconcilerTopology.TOTALS_STORE, "EUR:credits")).isEqualTo(9200);
    }

    @Test
    void malformedEventIsQuarantinedNotFatal() {
        entries.pipeInput("junk", "not json");
        entries.pipeInput("e1", entry("e1", posting("a", "DEBIT", 1, "USD"), posting("b", "CREDIT", 1, "USD")));

        assertThat(anomalies.readValue()).contains("unparseable");
        assertThat(store(ReconcilerTopology.META_STORE, "entries")).isEqualTo(1);
    }

    @Test
    void entryWithoutIdIsDeduplicatedByRecordKey() {
        String noId = "{\"description\":\"t\",\"postings\":["
                + posting("bank", "DEBIT", 300, "GBP") + "," + posting("dave", "CREDIT", 300, "GBP") + "]}";
        entries.pipeInput("k1", noId);
        entries.pipeInput("k1", noId); // same record key, so it is the same entry
        entries.pipeInput("k2", noId); // different key, so it is a different entry

        assertThat(store(ReconcilerTopology.META_STORE, "entries")).isEqualTo(2);
        assertThat(store(ReconcilerTopology.META_STORE, "duplicates")).isEqualTo(1);
        assertThat(store(ReconcilerTopology.TOTALS_STORE, "GBP:debits")).isEqualTo(600);
        assertThat(anomalies.isEmpty()).isTrue();
    }

    @Test
    void malformedEventAnomalyCarriesItsRecordKeyAndIsNotCountedAsAnEntry() {
        entries.pipeInput("junk-1", "{\"entryId\":");

        assertThat(anomalies.readValue()).contains("unparseable").contains("\"entryKey\":\"junk-1\"");
        assertThat(store(ReconcilerTopology.META_STORE, "entries")).isZero();
        assertThat(store(ReconcilerTopology.META_STORE, "duplicates")).isZero();
        assertThat(store(ReconcilerTopology.META_STORE, "anomalies")).isEqualTo(1);
    }

    @Test
    void entryUnbalancedInTwoCurrenciesRaisesOneAnomalyPerCurrencyAndReplayDoesNotRepeatThem() {
        String bad = entry("bad2",
                posting("payer", "DEBIT", 100, "USD"), posting("usd-clearing", "CREDIT", 90, "USD"),
                posting("eur-clearing", "DEBIT", 50, "EUR"), posting("payee", "CREDIT", 55, "EUR"));
        entries.pipeInput("bad2", bad);
        entries.pipeInput("bad2", bad); // redelivery must not report the same entry twice

        assertThat(anomalies.readValuesToList())
                .hasSize(2)
                .anySatisfy(a -> assertThat(a).contains("off by 10 minor units of USD"))
                .anySatisfy(a -> assertThat(a).contains("off by -5 minor units of EUR"));
        assertThat(store(ReconcilerTopology.META_STORE, "anomalies")).isEqualTo(2);
        assertThat(store(ReconcilerTopology.META_STORE, "duplicates")).isEqualTo(1);
        // the postings are still folded in, so the totals show the imbalance to the compare endpoint
        assertThat(store(ReconcilerTopology.TOTALS_STORE, "USD:debits")).isEqualTo(100);
        assertThat(store(ReconcilerTopology.TOTALS_STORE, "EUR:credits")).isEqualTo(55);
    }
}
