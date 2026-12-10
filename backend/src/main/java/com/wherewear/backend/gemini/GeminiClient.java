package com.wherewear.backend.gemini;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Base64;

/**
 * Thin client for Gemini's generateContent API (vision + text), used to
 * read a receipt photo and extract line items. Gemini's free tier (Google
 * AI Studio) is the reason this is Gemini and not Claude/GPT-4V - keeps the
 * receipt-import feature free, matching the rest of the app's free-tier
 * integrations. See README "Receipt import" section for setup and quota.
 */
@Component
public class GeminiClient {

    private final GeminiHttp http;

    @Value("${wherewear.gemini.model}")
    private String model;

    public GeminiClient(GeminiHttp http) {
        this.http = http;
    }

    /**
     * Sends one prompt + image, asking for JSON-only output (Gemini's
     * structured-output mode), and returns the model's raw text response.
     */
    public String generateJson(String prompt, byte[] imageBytes, String mimeType) {
        ObjectNode root = http.newBody();
        var parts = root.putArray("contents").addObject().putArray("parts");
        parts.addObject().put("text", prompt);
        parts.addObject().putObject("inline_data")
                .put("mime_type", mimeType)
                .put("data", Base64.getEncoder().encodeToString(imageBytes));
        root.putObject("generationConfig").put("responseMimeType", "application/json");

        return http.post(model, "generateContent", root, Duration.ofSeconds(45))
                .path("candidates").path(0).path("content").path("parts").path(0).path("text").asText();
    }
}
