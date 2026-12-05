package com.ambutrack.api.config;

import com.ambutrack.api.domain.dispatch.DispatchRanker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DispatchConfiguration {
    @Bean
    DispatchRanker dispatchRanker(
            @Value("${ambutrack.dispatch.road-factor:1.3}") double roadFactor,
            @Value("${ambutrack.dispatch.average-speed-kmh:40}") double averageSpeedKmh) {
        return new DispatchRanker(roadFactor, averageSpeedKmh);
    }
}
