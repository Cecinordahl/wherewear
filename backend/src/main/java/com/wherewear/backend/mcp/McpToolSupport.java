package com.wherewear.backend.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Shared plumbing for the MCP tool classes: argument parsing, name lookups
 * and turning results / service errors into CallToolResults.
 */
@Component
class McpToolSupport {

    static final String JPEG_DATA_URL_PREFIX = "data:image/jpeg;base64,";

    private final ObjectMapper objectMapper;

    McpToolSupport(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    CallToolResult success(Object payload) {
        try {
            return CallToolResult.builder()
                    .addTextContent(objectMapper.writeValueAsString(payload))
                    .isError(false)
                    .build();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize MCP tool result", e);
        }
    }

    static CallToolResult error(String message) {
        return CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    /**
     * Runs a tool body, reporting service-layer ResponseStatusExceptions
     * (not found, not yours, bad input) as tool errors Claude can act on,
     * instead of failing the whole JSON-RPC call.
     */
    static CallToolResult handlingServiceErrors(Supplier<CallToolResult> body) {
        try {
            return body.get();
        } catch (ResponseStatusException e) {
            return error(e.getReason() != null ? e.getReason() : e.getStatusCode().toString());
        }
    }

    static Optional<String> stringArgument(CallToolRequest request, String name) {
        Map<String, Object> arguments = request.arguments();
        if (arguments == null || !(arguments.get(name) instanceof String value) || value.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(value.trim());
    }

    static List<String> stringListArgument(CallToolRequest request, String name) {
        if (request.arguments() == null || !(request.arguments().get(name) instanceof List<?> values)) {
            return List.of();
        }
        return values.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .filter(value -> !value.isBlank())
                .distinct()
                .toList();
    }

    static boolean hasJpegPhoto(InventoryItemResponse item) {
        return item.photoDataUrl() != null && item.photoDataUrl().startsWith(JPEG_DATA_URL_PREFIX);
    }

    /** True if the argument was sent at all - lets "" mean "clear" for optional fields. */
    static boolean hasArgument(CallToolRequest request, String name) {
        return request.arguments() != null && request.arguments().get(name) instanceof String;
    }

    static Optional<LocationResponse> findLocation(List<LocationResponse> locations, String name) {
        return locations.stream()
                .filter(l -> l.name() != null && l.name().trim().equalsIgnoreCase(name))
                .findFirst();
    }

    static CallToolResult unknownLocation(String name, List<LocationResponse> locations) {
        String known = locations.stream().map(LocationResponse::name).collect(Collectors.joining(", "));
        return error("Unknown location '" + name + "'. Known locations: " + known + ".");
    }

    /** Case-insensitive match against the valid categories, returning the canonical spelling. */
    static Optional<String> findCategory(List<String> validCategories, String requested) {
        return validCategories.stream().filter(c -> c.equalsIgnoreCase(requested)).findFirst();
    }

    static CallToolResult unknownCategory(String requested, String locationName, List<String> validCategories) {
        return error("Category '" + requested + "' doesn't exist at " + locationName
                + ". Valid categories: " + String.join(", ", validCategories) + ".");
    }

    static Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        return required.isEmpty()
                ? Map.of("type", "object", "properties", properties)
                : Map.of("type", "object", "properties", properties, "required", required);
    }

    static Map<String, Object> stringProperty(String description) {
        return Map.of("type", "string", "description", description);
    }
}
