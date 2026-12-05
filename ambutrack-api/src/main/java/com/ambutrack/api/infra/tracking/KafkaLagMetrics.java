package com.ambutrack.api.infra.tracking;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.stereotype.Component;

@Component
public class KafkaLagMetrics {
    private final KafkaListenerEndpointRegistry listenerRegistry;

    public KafkaLagMetrics(
            KafkaListenerEndpointRegistry listenerRegistry, MeterRegistry meterRegistry) {
        this.listenerRegistry = listenerRegistry;
        Gauge.builder("kafka_consumer_lag_records", this, KafkaLagMetrics::maximumLag)
                .register(meterRegistry);
    }

    private double maximumLag() {
        return listenerRegistry.getListenerContainers().stream()
                .flatMap(container -> container.metrics().values().stream())
                .flatMap(metrics -> metrics.entrySet().stream())
                .filter(metric -> metric.getKey().name().equals("records-lag-max"))
                .map(metric -> metric.getValue().metricValue())
                .filter(Number.class::isInstance)
                .map(Number.class::cast)
                .mapToDouble(Number::doubleValue)
                .max()
                .orElse(0.0);
    }
}
