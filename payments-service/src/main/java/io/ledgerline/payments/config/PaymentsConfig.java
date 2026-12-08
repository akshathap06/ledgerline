package io.ledgerline.payments.config;

import io.ledgerline.contracts.fx.v1.FxServiceGrpc;
import io.ledgerline.payments.adapter.fx.FxGrpcClient;
import io.ledgerline.payments.adapter.ledger.LedgerHttpClient;
import io.ledgerline.payments.adapter.postgres.PostgresPaymentStore;
import io.ledgerline.payments.saga.PaymentSaga;
import io.ledgerline.payments.saga.Payments;
import io.ledgerline.payments.saga.Ports;
import io.ledgerline.payments.saga.SagaEngine;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.ImportGrpcClients;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

/** Wires the framework-free saga to its adapters: Postgres, the ledger over HTTP, FX over gRPC. */
@Configuration(proxyBeanMethods = false)
@ImportGrpcClients(target = "fx", types = FxServiceGrpc.FxServiceBlockingStub.class)
class PaymentsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    Ports.Store paymentStore(JdbcClient jdbc, PlatformTransactionManager txManager, MeterRegistry meters) {
        return new MeteredPaymentStore(new PostgresPaymentStore(jdbc, txManager), meters);
    }

    @Bean
    Ports.Ledger ledgerPort(@Value("${ledgerline.ledger.base-url}") String baseUrl,
                            @Value("${ledgerline.ledger.timeout:2s}") Duration timeout) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(timeout);
        return new LedgerHttpClient(RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader("X-Client-Id", "payments-service")
                .build());
    }

    @Bean
    Ports.Fx fxPort(FxServiceGrpc.FxServiceBlockingStub stub, @Value("${ledgerline.fx.deadline:2s}") Duration deadline) {
        return new FxGrpcClient(stub, deadline);
    }

    @Bean
    SagaEngine sagaEngine(Ports.Store store, Ports.Ledger ledger, Ports.Fx fx, Clock clock,
                          @Value("${ledgerline.saga.max-attempts:8}") int maxAttempts,
                          @Value("${ledgerline.saga.base-delay:200ms}") Duration baseDelay,
                          @Value("${ledgerline.saga.max-delay:30s}") Duration maxDelay) {
        return new SagaEngine(store, new PaymentSaga(ledger, fx), clock, workerId(), maxAttempts, baseDelay, maxDelay,
                () -> ThreadLocalRandom.current().nextDouble());
    }

    @Bean
    Payments payments(Ports.Store store, SagaEngine engine, Clock clock) {
        return new Payments(store, engine, clock, UUID::randomUUID);
    }

    private static String workerId() {
        try {
            return InetAddress.getLocalHost().getHostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
        } catch (UnknownHostException e) {
            return "worker-" + UUID.randomUUID();
        }
    }
}
