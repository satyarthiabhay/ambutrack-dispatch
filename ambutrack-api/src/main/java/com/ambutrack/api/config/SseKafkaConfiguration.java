package com.ambutrack.api.config;

import com.ambutrack.common.LocationPing;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.support.serializer.JsonDeserializer;

@Configuration
public class SseKafkaConfiguration {
    @Bean
    ConsumerFactory<String, LocationPing> sseConsumerFactory(
            @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
        Map<String, Object> properties = new HashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        JsonDeserializer<LocationPing> valueDeserializer =
                new JsonDeserializer<>(LocationPing.class);
        valueDeserializer.addTrustedPackages("com.ambutrack.common");
        return new DefaultKafkaConsumerFactory<>(
                properties, new StringDeserializer(), valueDeserializer);
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, LocationPing>
            sseKafkaListenerContainerFactory(
                    ConsumerFactory<String, LocationPing> sseConsumerFactory) {
        ConcurrentKafkaListenerContainerFactory<String, LocationPing> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(sseConsumerFactory);
        return factory;
    }
}
