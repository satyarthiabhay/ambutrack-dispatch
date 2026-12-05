package com.ambutrack.api.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfiguration {
    @Bean
    NewTopic ambulanceLocationsTopic() {
        return TopicBuilder.name("ambulance.locations")
                .partitions(6)
                .replicas(1)
                .build();
    }

    @Bean
    NewTopic ambulanceLocationsDltTopic() {
        return TopicBuilder.name("ambulance.locations.dlt")
                .partitions(6)
                .replicas(1)
                .build();
    }
}
