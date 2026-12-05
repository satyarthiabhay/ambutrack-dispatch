package com.ambutrack.simulator.infra;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import com.ambutrack.simulator.domain.AmbulanceMovementSimulator;
import com.ambutrack.simulator.domain.SimulatedAmbulance;
public final class AmbuTrackSimulatorClient {
    private final String apiUrl;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AmbuTrackSimulatorClient(String apiUrl, ObjectMapper objectMapper, Clock clock) {
        this.apiUrl = apiUrl.endsWith("/")
                ? apiUrl.substring(0, apiUrl.length() - 1)
                : apiUrl;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.httpClient = HttpClient.newHttpClient();
    }

    public List<RegisteredAmbulance> registerFleet(List<SimulatedAmbulance> fleet)
            throws IOException, InterruptedException {
        String dispatcherToken = issueDevToken("DISPATCHER", null);
        List<RegisteredAmbulance> registered = new ArrayList<>(fleet.size());
        for (SimulatedAmbulance ambulance : fleet) {
            JsonNode response = sendJson(
                    "PUT",
                    "/v1/ambulances/" + ambulance.callSign(),
                    dispatcherToken,
                    new RegistrationRequest("BLS"));
            UUID id = UUID.fromString(response.path("ambulanceId").asText());
            String driverToken = issueDevToken("DRIVER", id);
            registered.add(new RegisteredAmbulance(ambulance.callSign(), id, driverToken));
        }
        return List.copyOf(registered);
    }

    public void postPings(
            List<SimulatedAmbulance> fleet, List<RegisteredAmbulance> registered)
            throws IOException, InterruptedException {
        for (int start = 0; start < fleet.size(); start += 50) {
            int end = Math.min(start + 50, fleet.size());
            for (int index = start; index < end; index++) {
                SimulatedAmbulance ambulance = fleet.get(index);
                RegisteredAmbulance registeredAmbulance = registered.get(index);
                Ping ping = new Ping(
                        ambulance.lat(),
                        ambulance.lon(),
                        ambulance.speedKmh(),
                        ambulance.heading(),
                        clock.instant().toString());
                sendJson(
                        "POST",
                        "/v1/ambulances/" + registeredAmbulance.ambulanceId() + "/pings",
                        registeredAmbulance.driverToken(),
                        List.of(ping));
            }
        }
    }

    public JsonNode findMyPendingOffer(RegisteredAmbulance ambulance)
            throws IOException, InterruptedException {
        return sendJson(
                "GET",
                "/v1/offers/mine",
                ambulance.driverToken(),
                null);
    }

    public void acceptOffer(RegisteredAmbulance ambulance, UUID offerId)
            throws IOException, InterruptedException {
        sendJson(
                "POST",
                "/v1/offers/" + offerId + "/accept",
                ambulance.driverToken(),
                null);
    }

    public void updateTripStatus(
            RegisteredAmbulance ambulance, UUID tripId, String status)
            throws IOException, InterruptedException {
        sendJson(
                "POST",
                "/v1/trips/" + tripId + "/status",
                ambulance.driverToken(),
                new StatusRequest(status));
    }

    public void autoAcceptOffers(
            List<RegisteredAmbulance> fleet,
            double acceptProbability,
            Random random,
            AutoAcceptCoordinator coordinator)
            throws IOException, InterruptedException {
        for (RegisteredAmbulance ambulance : fleet) {
            if (coordinator.isActive(ambulance.callSign())) {
                continue;
            }
            JsonNode offer = findMyPendingOffer(ambulance);
            if (!offer.hasNonNull("offerId") || random.nextDouble() >= acceptProbability) {
                continue;
            }
            UUID offerId = UUID.fromString(offer.path("offerId").asText());
            UUID tripId = UUID.fromString(offer.path("tripId").asText());
            double pickupLat = offer.path("pickup").path("lat").asDouble();
            double pickupLon = offer.path("pickup").path("lon").asDouble();
            acceptOffer(ambulance, offerId);
            updateTripStatus(ambulance, tripId, "EN_ROUTE_TO_PATIENT");
            coordinator.add(
                    ambulance.callSign(),
                    ambulance,
                    tripId,
                    new AmbulanceMovementSimulator.Pickup(pickupLat, pickupLon));
        }
    }

    private String issueDevToken(String role, UUID ambulanceId)
            throws IOException, InterruptedException {
        JsonNode response = sendJson(
                "POST",
                "/dev/token",
                null,
                new TokenRequest(role, ambulanceId));
        String token = response.path("accessToken").asText();
        if (token.isBlank()) {
            throw new IllegalStateException("Dev token endpoint returned no access token");
        }
        return token;
    }

    private JsonNode sendJson(String method, String path, String token, Object body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(apiUrl + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        request.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(
                                objectMapper.writeValueAsString(body)));
        HttpResponse<String> response =
                httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException(
                    method + " " + path + " failed with HTTP " + response.statusCode());
        }
        if (response.body().isBlank()) {
            return objectMapper.createObjectNode();
        }
        return objectMapper.readTree(response.body());
    }

    public record RegisteredAmbulance(
            String callSign, UUID ambulanceId, String driverToken) {
    }

    private record RegistrationRequest(String capability) {
    }

    private record TokenRequest(String role, UUID ambulanceId) {
    }

    private record StatusRequest(String status) {
    }

    private record Ping(
            double lat,
            double lon,
            double speedKmh,
            double heading,
            String timestamp) {
    }
}
