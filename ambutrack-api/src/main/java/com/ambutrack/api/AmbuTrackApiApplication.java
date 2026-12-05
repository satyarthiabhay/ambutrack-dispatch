package com.ambutrack.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AmbuTrackApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(AmbuTrackApiApplication.class, args);
    }
}
