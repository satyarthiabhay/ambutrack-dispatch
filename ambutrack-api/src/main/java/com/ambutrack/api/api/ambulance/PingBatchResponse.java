package com.ambutrack.api.api.ambulance;

import java.util.List;

public record PingBatchResponse(int accepted, List<RejectedPing> rejected) {
}
