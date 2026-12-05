package com.ambutrack.processor.infra;

import com.ambutrack.common.LocationPing;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class LocationUpdaterListener {
    private final RedisLocationUpdater locationUpdater;
    private final MeterRegistry meterRegistry;

    public LocationUpdaterListener(
            RedisLocationUpdater locationUpdater, MeterRegistry meterRegistry) {
        this.locationUpdater = locationUpdater;
        this.meterRegistry = meterRegistry;
    }

    @KafkaListener(
            topics = "ambulance.locations",
            groupId = "location-updater",
            containerFactory = "locationKafkaListenerContainerFactory")
    public void onLocationPing(LocationPing ping) {
        meterRegistry.counter("pings_processed_total").increment();
        RedisLocationUpdater.UpdateResult result = locationUpdater.update(ping);
        if (result == RedisLocationUpdater.UpdateResult.ANOMALOUS) {
            meterRegistry.counter("ping_anomalous_total").increment();
        } else if (result == RedisLocationUpdater.UpdateResult.OUT_OF_ORDER) {
            meterRegistry.counter("ping_out_of_order_total").increment();
        }
    }
}
