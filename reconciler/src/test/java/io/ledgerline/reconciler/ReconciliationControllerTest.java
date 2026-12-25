package io.ledgerline.reconciler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StoreQueryParameters;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;

/**
 * The report is only served while the streams are RUNNING, and the per-shard store rows are summed
 * into one total per key before being split into per-currency debits and credits.
 */
class ReconciliationControllerTest {

    // Never contacted: compare() must answer 503 before calling the ledger while streams are down.
    private static final String UNREACHABLE_LEDGER = "http://127.0.0.1:1";

    @Test
    void reconciliationIs503WhenStreamsWereNeverCreated() {
        StreamsBuilderFactoryBean factory = mock(StreamsBuilderFactoryBean.class);
        when(factory.getKafkaStreams()).thenReturn(null);
        ReconciliationController controller = controllerFor(factory);

        assertThat(controller.reconciliation().getStatusCode().value()).isEqualTo(503);
        assertThat(controller.compare().getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void reconciliationIs503WhileRebalancing() {
        KafkaStreams streams = mock(KafkaStreams.class);
        when(streams.state()).thenReturn(KafkaStreams.State.REBALANCING);
        ReconciliationController controller = controllerFor(factoryFor(streams));

        assertThat(controller.reconciliation().getStatusCode().value()).isEqualTo(503);
        assertThat(controller.compare().getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void reportSumsShardsAndSplitsDebitsFromCredits() {
        // Two shards each hold their own "USD:debits" row; the report must add them together.
        KafkaStreams streams = runningStreams(
                List.of(KeyValue.pair("USD:debits", 700L), KeyValue.pair("USD:credits", 500L),
                        KeyValue.pair("USD:debits", 300L), KeyValue.pair("USD:credits", 500L),
                        KeyValue.pair("JPY:debits", 42L)),
                List.of(KeyValue.pair("entries", 3L), KeyValue.pair("entries", 2L), KeyValue.pair("duplicates", 1L)));

        ResponseEntity<ReconciliationController.Report> response = controllerFor(factoryFor(streams)).reconciliation();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        ReconciliationController.Report report = response.getBody();
        assertThat(report.streamState()).isEqualTo("RUNNING");
        assertThat(report.entries()).isEqualTo(5);
        assertThat(report.duplicatesDropped()).isEqualTo(1);
        assertThat(report.anomalies()).isZero();
        assertThat(report.currencies()).isEqualTo(Map.of(
                "JPY", new ReconciliationController.CurrencyTotals(42, 0, 42),
                "USD", new ReconciliationController.CurrencyTotals(1000, 1000, 0)));
        assertThat(report.currencies().keySet()).containsExactly("JPY", "USD");
    }

    @Test
    void gaugesReadZeroWhileStreamsAreDown() {
        StreamsBuilderFactoryBean factory = mock(StreamsBuilderFactoryBean.class);
        when(factory.getKafkaStreams()).thenReturn(null);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new ReconciliationController(factory, meters, UNREACHABLE_LEDGER);

        assertThat(meters.get("ledgerline.reconciler.anomalies").gauge().value()).isZero();
        assertThat(meters.get("ledgerline.reconciler.duplicates").gauge().value()).isZero();
    }

    private static ReconciliationController controllerFor(StreamsBuilderFactoryBean factory) {
        return new ReconciliationController(factory, new SimpleMeterRegistry(), UNREACHABLE_LEDGER);
    }

    private static StreamsBuilderFactoryBean factoryFor(KafkaStreams streams) {
        StreamsBuilderFactoryBean factory = mock(StreamsBuilderFactoryBean.class);
        when(factory.getKafkaStreams()).thenReturn(streams);
        return factory;
    }

    @SuppressWarnings("unchecked")
    private static KafkaStreams runningStreams(List<KeyValue<String, Long>> totals, List<KeyValue<String, Long>> meta) {
        ReadOnlyKeyValueStore<String, Long> totalsStore = mock(ReadOnlyKeyValueStore.class);
        when(totalsStore.all()).thenAnswer(inv -> iterator(totals));
        ReadOnlyKeyValueStore<String, Long> metaStore = mock(ReadOnlyKeyValueStore.class);
        when(metaStore.all()).thenAnswer(inv -> iterator(meta));

        KafkaStreams streams = mock(KafkaStreams.class);
        when(streams.state()).thenReturn(KafkaStreams.State.RUNNING);
        when(streams.store(any(StoreQueryParameters.class))).thenAnswer(inv -> {
            StoreQueryParameters<?> params = inv.getArgument(0);
            return ReconcilerTopology.TOTALS_STORE.equals(params.storeName()) ? totalsStore : metaStore;
        });
        return streams;
    }

    private static KeyValueIterator<String, Long> iterator(List<KeyValue<String, Long>> rows) {
        Iterator<KeyValue<String, Long>> it = rows.iterator();
        return new KeyValueIterator<>() {
            @Override public boolean hasNext() { return it.hasNext(); }
            @Override public KeyValue<String, Long> next() { return it.next(); }
            @Override public void close() {}
            @Override public String peekNextKey() { throw new UnsupportedOperationException(); }
        };
    }
}
