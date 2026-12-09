package com.wherewear.backend.security;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Personal API keys for the MCP endpoint ("option A" - see
 * McpCredentialResolver for how this is swapped for OAuth later).
 *
 * Only SHA-256 hashes of keys are configured, never the keys themselves:
 * wherewear.mcp.api-keys = "sha256hex:firebaseUid,sha256hex:firebaseUid".
 *
 * The key is read from "Authorization: Bearer <key>" or, because Claude's
 * custom-connector form takes only a URL, from the "key" query parameter.
 */
@Component
public class ApiKeyCredentialResolver implements McpCredentialResolver {

    static final String QUERY_PARAM = "key";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Logger log = LoggerFactory.getLogger(ApiKeyCredentialResolver.class);

    private final List<ApiKey> apiKeys;

    public ApiKeyCredentialResolver(@Value("${wherewear.mcp.api-keys:}") String apiKeysConfig) {
        this.apiKeys = parse(apiKeysConfig);
        if (apiKeys.isEmpty()) {
            log.warn("No MCP API keys configured (WHEREWEAR_MCP_API_KEYS) - /mcp will reject every request");
        }
    }

    @Override
    public Optional<String> resolveUserId(HttpServletRequest request) {
        return extractKey(request)
                .map(ApiKeyCredentialResolver::sha256)
                .flatMap(this::findUserId);
    }

    private Optional<String> findUserId(byte[] presentedHash) {
        // Check every key (no early exit) with a constant-time compare, so
        // response timing doesn't reveal how close a guess was.
        String match = null;
        for (ApiKey apiKey : apiKeys) {
            if (MessageDigest.isEqual(apiKey.hash(), presentedHash)) {
                match = apiKey.userId();
            }
        }
        return Optional.ofNullable(match);
    }

    private static Optional<String> extractKey(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            return nonBlank(header.substring(BEARER_PREFIX.length()));
        }
        return nonBlank(request.getParameter(QUERY_PARAM));
    }

    private static Optional<String> nonBlank(String value) {
        return (value == null || value.isBlank()) ? Optional.empty() : Optional.of(value.trim());
    }

    static List<ApiKey> parse(String config) {
        if (config == null || config.isBlank()) {
            return List.of();
        }
        return Arrays.stream(config.split(","))
                .map(String::trim)
                .filter(entry -> !entry.isEmpty())
                .map(ApiKeyCredentialResolver::parseEntry)
                .toList();
    }

    private static ApiKey parseEntry(String entry) {
        int separator = entry.indexOf(':');
        if (separator <= 0 || separator == entry.length() - 1) {
            throw new IllegalStateException("Invalid wherewear.mcp.api-keys entry - expected 'sha256hex:userId'");
        }
        String hashHex = entry.substring(0, separator).trim();
        String userId = entry.substring(separator + 1).trim();
        if (hashHex.length() != 64) {
            throw new IllegalStateException("Invalid wherewear.mcp.api-keys entry - hash must be 64 hex chars (SHA-256)");
        }
        return new ApiKey(HexFormat.of().parseHex(hashHex), userId);
    }

    static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    record ApiKey(byte[] hash, String userId) {
    }
}
