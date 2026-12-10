package com.wherewear.backend.gemini;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

/**
 * Shared transport for Gemini API calls: auth header, timeouts, and retry on
 * the free tier's routine 503 (overloaded) / 429 (rate limited) responses.
 */
@Component
class GeminiHttp {

    private static final String BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final int MAX_ATTEMPTS = 3;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${wherewear.gemini.api-key}")
    private String apiKey;

    ObjectNode newBody() {
        return objectMapper.createObjectNode();
    }

    /**
     * POSTs {@code body} to {@code models/<model>:<method>} and returns the
     * parsed response, retrying transient failures with backoff.
     */
    JsonNode post(String model, String method, ObjectNode body, Duration timeout) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE,
                    "AI features aren't configured yet (missing GEMINI_API_KEY). See README.");
        }

        String requestBody;
        try {
            requestBody = objectMapper.writeValueAsString(body);
        } catch (IOException e) {
            throw new ResponseStatusException(BAD_GATEWAY, "Failed to reach Gemini", e);
        }
        // Newer Google-issued keys (the "AQ." prefix format) 401 with
        // ACCESS_TOKEN_TYPE_UNSUPPORTED when passed as a ?key= query param -
        // the x-goog-api-key header works for both old (AIza...) and new key formats.
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + model + ":" + method))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return objectMapper.readTree(response.body());
                }
                boolean transientError = response.statusCode() == 503 || response.statusCode() == 429;
                if (!transientError || attempt == MAX_ATTEMPTS) {
                    throw new ResponseStatusException(BAD_GATEWAY,
                            "Gemini request failed: " + response.statusCode() + " - " + extractErrorMessage(response.body()));
                }
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    throw new ResponseStatusException(BAD_GATEWAY, "Failed to reach Gemini", e);
                }
                if (attempt == MAX_ATTEMPTS) {
                    throw new ResponseStatusException(BAD_GATEWAY, "Failed to reach Gemini", e);
                }
            }
            sleepBeforeRetry(attempt);
        }
        throw new ResponseStatusException(BAD_GATEWAY, "Gemini request failed after retries");
    }

    private String extractErrorMessage(String responseBody) {
        try {
            return objectMapper.readTree(responseBody).path("error").path("message").asText("(no detail)");
        } catch (IOException e) {
            return "(no detail)";
        }
    }

    private static void sleepBeforeRetry(int attempt) {
        try {
            Thread.sleep(Duration.ofMillis(500L * attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(BAD_GATEWAY, "Failed to reach Gemini", e);
        }
    }
}
