package com.ambutrack.api.infra.triage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.ambutrack.api.domain.triage.Severity;
import com.ambutrack.api.domain.triage.TriageClassifier;
import com.ambutrack.api.domain.triage.TriageInput;
import com.ambutrack.api.domain.triage.TriageResult;
@Component
public class GroqTriageClassifier implements TriageClassifier {
    private static final String SYSTEM_PROMPT =
            "Classify emergency severity. Return JSON only with exactly severity, confidence, "
                    + "and reason. severity must be LOW, MEDIUM, or CRITICAL; confidence must "
                    + "be 0..1. Use only notes and patientCount.";

    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public GroqTriageClassifier(
            @Value("${GROQ_CHAT_COMPLETIONS_URL:https://api.groq.com/openai/v1/chat/completions}")
                    String endpoint,
            @Value("${GROQ_API_KEY:}") String apiKey,
            @Value("${GROQ_MODEL:}") String model,
            @Value("${AMBUTRACK_TRIAGE_TIMEOUT_MS:1500}") int timeoutMs,
            ObjectMapper objectMapper) {
        if (timeoutMs < 1) {
            throw new IllegalArgumentException("AMBUTRACK_TRIAGE_TIMEOUT_MS must be positive");
        }
        try {
            this.endpoint = URI.create(endpoint);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid Groq chat completions URL", exception);
        }
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder().connectTimeout(this.timeout).build();
        this.objectMapper = objectMapper;
    }

    GroqTriageClassifier(
            String endpoint,
            String apiKey,
            String model,
            Duration timeout,
            ObjectMapper objectMapper) {
        this(endpoint, apiKey, model, Math.toIntExact(timeout.toMillis()), objectMapper);
    }

    @Override
    public TriageResult classify(TriageInput input) {
        if (apiKey == null || apiKey.isBlank() || model == null || model.isBlank()) {
            throw new TriageProviderException(
                    "provider_error", "Groq API key and model must be configured");
        }

        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(requestBody(input))))
                    .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new TriageProviderException(
                        "provider_error", "Groq returned HTTP " + response.statusCode());
            }
            return parseResponse(response.body());
        } catch (java.net.http.HttpTimeoutException exception) {
            throw new TriageProviderException(
                    "timeout", "Groq triage request timed out", exception);
        } catch (JsonProcessingException exception) {
            throw new TriageProviderException(
                    "invalid_response", "Groq returned invalid JSON", exception);
        } catch (IOException exception) {
            throw new TriageProviderException(
                    "provider_error", "Groq triage request failed", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TriageProviderException(
                    "provider_error", "Groq triage request was interrupted", exception);
        }
    }

    private Map<String, Object> requestBody(TriageInput input) {
        Map<String, Object> userContent = new LinkedHashMap<>();
        userContent.put("notes", input.notes());
        userContent.put("patientCount", input.patientCount());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0);
        body.put("response_format", Map.of("type", "json_object"));
        body.put("messages", List.of(
                Map.of("role", "system", "content", SYSTEM_PROMPT),
                Map.of(
                        "role",
                        "user",
                        "content",
                        writeJson(userContent))));
        return body;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new TriageProviderException(
                    "provider_error", "Unable to serialize Groq request", exception);
        }
    }

    private TriageResult parseResponse(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.size() != 1) {
                throw invalidResponse("Groq response must contain exactly one choice");
            }
            JsonNode content = choices.get(0).path("message").path("content");
            if (!content.isTextual()) {
                throw invalidResponse("Groq response content must be JSON text");
            }

            JsonNode result = objectMapper.readTree(content.asText());
            if (!result.isObject()
                    || result.size() != 3
                    || !result.has("severity")
                    || !result.has("confidence")
                    || !result.has("reason")
                    || !result.path("severity").isTextual()
                    || !result.path("confidence").isNumber()
                    || !result.path("reason").isTextual()) {
                throw invalidResponse("Groq triage JSON has an invalid shape");
            }

            Severity severity;
            try {
                severity = Severity.valueOf(result.path("severity").textValue());
            } catch (IllegalArgumentException exception) {
                throw invalidResponse("Groq returned an unknown severity", exception);
            }
            double confidence = result.path("confidence").doubleValue();
            if (confidence < 0 || confidence > 1) {
                throw invalidResponse("Groq confidence must be between 0 and 1");
            }
            return new TriageResult(
                    severity,
                    result.path("reason").textValue(),
                    "AI",
                    model,
                    confidence,
                    null,
                    0);
        } catch (JsonProcessingException exception) {
            throw invalidResponse("Groq response contained malformed JSON", exception);
        }
    }

    private TriageProviderException invalidResponse(String message) {
        return new TriageProviderException("invalid_response", message);
    }

    private TriageProviderException invalidResponse(String message, Throwable cause) {
        return new TriageProviderException("invalid_response", message, cause);
    }
}
