package com.ambutrack.api.api.intake;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ambutrack.api.infra.intake.EmergencyIntakeService;
@RestController
@RequestMapping("/v1/emergencies")
public class EmergencyController {
    private final EmergencyIntakeService emergencyIntakeService;

    public EmergencyController(EmergencyIntakeService emergencyIntakeService) {
        this.emergencyIntakeService = emergencyIntakeService;
    }

    @PostMapping
    public ResponseEntity<EmergencyResponse> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody EmergencyRequest request) {
        EmergencyIntakeService.IntakeResult result =
                emergencyIntakeService.create(idempotencyKey, request);
        return ResponseEntity.status(result.replay() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(result.response());
    }
}
