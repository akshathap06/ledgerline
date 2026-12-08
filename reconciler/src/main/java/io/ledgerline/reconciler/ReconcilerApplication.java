package io.ledgerline.reconciler;

import org.apache.kafka.streams.StreamsBuilder;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.EnableKafkaStreams;

@SpringBootApplication
@EnableKafkaStreams
public class ReconcilerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReconcilerApplication.class, args);
    }

    /** Registers the topology with the {@link StreamsBuilder} Spring manages and starts. */
    @Autowired
    void registerTopology(StreamsBuilder builder) {
        ReconcilerTopology.build(builder);
    }
}
