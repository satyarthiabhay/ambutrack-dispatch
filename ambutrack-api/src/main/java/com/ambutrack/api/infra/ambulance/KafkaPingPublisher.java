package com.ambutrack.api.infra.ambulance;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

@Service
public class KafkaPingPublisher {
    private static final String TOPIC = "ambulance.locations";
    private static final long ACK_TIMEOUT_SECONDS = 2;

    private final KafkaTemplate<Object, Object> kafkaTemplate;

    public KafkaPingPublisher(KafkaTemplate<Object, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public void publish(com.ambutrack.common.LocationPing ping) {
        try {
            kafkaTemplate.send(TOPIC, ping.ambulanceId().toString(), ping)
                    .get(ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PingBrokerUnavailableException(exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new PingBrokerUnavailableException(exception);
        } catch (KafkaException exception) {
            throw new PingBrokerUnavailableException(exception);
        }
    }
}
