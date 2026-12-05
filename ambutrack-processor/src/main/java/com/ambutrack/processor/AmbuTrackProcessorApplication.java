package com.ambutrack.processor;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.kafka.annotation.EnableKafka;

@SpringBootApplication
@EnableKafka
public class AmbuTrackProcessorApplication {
    public static void main(String[] args) {
        SpringApplication.run(AmbuTrackProcessorApplication.class, args);
    }
}
