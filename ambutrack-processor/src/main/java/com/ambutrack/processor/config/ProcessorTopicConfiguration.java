package com.ambutrack.processor.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class ProcessorTopicConfiguration {
    @Bean
    NewTopic processorLocationTopic() {
        return TopicBuilder.name("ambulance.locations")
                .partitions(6)
                .replicas(1)
                .build();
    }

    @Bean
    NewTopic processorLocationDltTopic() {
        return TopicBuilder.name("ambulance.locations.dlt")
                .partitions(6)
                .replicas(1)
                .build();
    }
}
