package com.ambutrack.api.api.ambulance;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ambutrack.api.infra.ambulance.AmbulanceRegistrationService;
@RestController
@RequestMapping("/v1/ambulances")
public class AmbulanceController {
    private final AmbulanceRegistrationService registrationService;

    public AmbulanceController(AmbulanceRegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    @PutMapping("/{callSign}")
    @PreAuthorize("hasRole('DISPATCHER')")
    public AmbulanceRegistrationResponse register(
            @PathVariable("callSign") @NotBlank String callSign,
            @Valid @RequestBody AmbulanceRegistrationRequest request) {
        return registrationService.register(callSign, request.capability());
    }
}
