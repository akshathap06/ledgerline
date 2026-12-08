package io.ledgerline.reconciler;

import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.Stores;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rebuilds the ledger's totals from its event stream, independently of the ledger database.
 *
 * <p>Input: {@code ledger.journal_entry}, one event per committed journal entry, produced by
 * Debezium from the transactional outbox. Debezium delivers at least once (a connector restart
 * can replay events), so the topology first drops entries it has already counted, keyed by entry
 * id. It then checks that each entry balances per currency, publishes any that do not to
 * {@code ledger.anomalies}, and folds the postings into per-currency debit/credit totals and
 * per-account balances held in local state stores (backed by changelog topics, so they survive
 * restarts). With {@code processing.guarantee=exactly_once_v2}, a store update and its input
 * offset commit atomically.
 */
public final class ReconcilerTopology {

    public static final String ENTRIES_TOPIC = "ledger.journal_entry";
    public static final String ANOMALIES_TOPIC = "ledger.anomalies";
    public static final String SEEN_STORE = "seen-entries";
    public static final String TOTALS_STORE = "currency-totals";
    public static final String ACCOUNTS_STORE = "account-balances";
    public static final String META_STORE = "reconciler-meta";

    private ReconcilerTopology() {}

    public static void build(StreamsBuilder builder) {
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(SEEN_STORE), Serdes.String(), Serdes.Long()));
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(TOTALS_STORE), Serdes.String(), Serdes.Long()));
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(ACCOUNTS_STORE), Serdes.String(), Serdes.Long()));
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(META_STORE), Serdes.String(), Serdes.Long()));

        builder.stream(ENTRIES_TOPIC, Consumed.with(Serdes.String(), Serdes.String()))
                .process(EntryProcessor::new, SEEN_STORE, TOTALS_STORE, ACCOUNTS_STORE, META_STORE)
                .to(ANOMALIES_TOPIC, Produced.with(Serdes.String(), Serdes.String()));
    }

    /** Totals are stored under "USD:debits" / "USD:credits"; counters under "entries", "duplicates", "anomalies". */
    static final class EntryProcessor implements Processor<String, String, String, String> {

        private static final JsonMapper JSON = JsonMapper.builder().build();

        private ProcessorContext<String, String> context;
        private KeyValueStore<String, Long> seen;
        private KeyValueStore<String, Long> totals;
        private KeyValueStore<String, Long> accounts;
        private KeyValueStore<String, Long> meta;

        @Override
        public void init(ProcessorContext<String, String> context) {
            this.context = context;
            this.seen = context.getStateStore(SEEN_STORE);
            this.totals = context.getStateStore(TOTALS_STORE);
            this.accounts = context.getStateStore(ACCOUNTS_STORE);
            this.meta = context.getStateStore(META_STORE);
        }

        @Override
        public void process(Record<String, String> record) {
            JsonNode entry;
            try {
                entry = JSON.readTree(record.value());
            } catch (RuntimeException malformed) {
                anomaly(record, "unparseable", "event is not valid JSON");
                return;
            }
            String entryId = entry.hasNonNull("entryId") ? entry.get("entryId").asString() : record.key();
            if (seen.get(entryId) != null) {
                increment(meta, "duplicates", 1);
                return;
            }
            seen.put(entryId, record.timestamp());
            increment(meta, "entries", 1);

            Map<String, Long> net = new HashMap<>();
            for (JsonNode posting : entry.path("postings")) {
                String currency = posting.path("currency").asString();
                long amount = posting.path("amountMinor").asLong();
                boolean debit = "DEBIT".equals(posting.path("side").asString());
                net.merge(currency, debit ? amount : -amount, Math::addExact);
                increment(totals, currency + (debit ? ":debits" : ":credits"), amount);
                increment(accounts, posting.path("account").asString(), debit ? amount : -amount);
            }
            net.forEach((currency, off) -> {
                if (off != 0) {
                    anomaly(record, "unbalanced", "entry " + entryId + " is off by " + off + " minor units of " + currency);
                }
            });
        }

        private void anomaly(Record<String, String> record, String kind, String detail) {
            increment(meta, "anomalies", 1);
            String json = JSON.writeValueAsString(Map.of("kind", kind, "detail", detail, "entryKey", String.valueOf(record.key())));
            context.forward(record.withValue(json));
        }

        private static void increment(KeyValueStore<String, Long> store, String key, long by) {
            Long current = store.get(key);
            store.put(key, Math.addExact(current == null ? 0L : current, by));
        }
    }
}
