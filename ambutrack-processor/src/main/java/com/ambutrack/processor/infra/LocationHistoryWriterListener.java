package com.ambutrack.processor.infra;

import com.ambutrack.common.LocationPing;
import java.util.List;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
public class LocationHistoryWriterListener {
    private final LocationHistoryWriter historyWriter;

    public LocationHistoryWriterListener(LocationHistoryWriter historyWriter) {
        this.historyWriter = historyWriter;
    }

    @KafkaListener(
            topics = "ambulance.locations",
            groupId = "history-writer",
            containerFactory = "batchKafkaListenerContainerFactory")
    public void onLocationBatch(List<LocationPing> pings, Acknowledgment acknowledgment) {
        historyWriter.persistBatch(pings);
        acknowledgment.acknowledge();
    }
}
