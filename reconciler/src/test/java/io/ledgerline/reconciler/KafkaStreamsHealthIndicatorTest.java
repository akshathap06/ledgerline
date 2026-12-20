package io.ledgerline.reconciler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.kafka.streams.KafkaStreams;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;

/** Readiness follows the stream thread state: only RUNNING and REBALANCING count as up. */
class KafkaStreamsHealthIndicatorTest {

    @Test
    void downWithNotStartedWhenStreamsWereNeverCreated() {
        StreamsBuilderFactoryBean factory = mock(StreamsBuilderFactoryBean.class);
        when(factory.getKafkaStreams()).thenReturn(null);

        Health health = new KafkaStreamsHealthIndicator(factory).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("state", "NOT_STARTED");
    }

    @ParameterizedTest
    @EnumSource(KafkaStreams.State.class)
    void upOnlyWhileRunningOrRebalancing(KafkaStreams.State state) {
        Health health = healthFor(state);

        boolean expectedUp = state == KafkaStreams.State.RUNNING || state == KafkaStreams.State.REBALANCING;
        assertThat(health.getStatus()).isEqualTo(expectedUp ? Status.UP : Status.DOWN);
        assertThat(health.getDetails()).containsEntry("state", state.name());
    }

    @Test
    void errorStateFailsReadiness() {
        assertThat(healthFor(KafkaStreams.State.ERROR).getStatus()).isEqualTo(Status.DOWN);
        assertThat(healthFor(KafkaStreams.State.PENDING_ERROR).getStatus()).isEqualTo(Status.DOWN);
    }

    private static Health healthFor(KafkaStreams.State state) {
        KafkaStreams streams = mock(KafkaStreams.class);
        when(streams.state()).thenReturn(state);
        StreamsBuilderFactoryBean factory = mock(StreamsBuilderFactoryBean.class);
        when(factory.getKafkaStreams()).thenReturn(streams);
        return new KafkaStreamsHealthIndicator(factory).health();
    }
}
