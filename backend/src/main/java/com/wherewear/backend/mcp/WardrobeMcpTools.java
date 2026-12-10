package com.wherewear.backend.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.service.InventoryItemService;
import com.wherewear.backend.service.LocationService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Read-only MCP tools exposing what the user keeps at each location, so
 * Claude can build packing lists that skip what's already there.
 *
 * Thin adapter over LocationService / InventoryItemService: no business
 * logic here, only argument parsing and mapping to compact, photo-free
 * responses (photoDataUrl is base64 and would flood the model's context).
 */
@Component
public class WardrobeMcpTools {

    static final String LIST_LOCATIONS = "list_locations";
    static final String LIST_ITEMS = "list_items";

    private static final ToolAnnotations READ_ONLY = ToolAnnotations.builder()
            .readOnlyHint(true)
            .destructiveHint(false)
            .idempotentHint(true)
            .openWorldHint(false)
            .build();

    private final LocationService locationService;
    private final InventoryItemService inventoryItemService;
    private final ObjectMapper objectMapper;

    public WardrobeMcpTools(LocationService locationService, InventoryItemService inventoryItemService,
                            ObjectMapper objectMapper) {
        this.locationService = locationService;
        this.inventoryItemService = inventoryItemService;
        this.objectMapper = objectMapper;
    }

    public List<SyncToolSpecification> toolSpecifications() {
        return List.of(
                new SyncToolSpecification(listLocationsTool(), this::listLocations),
                new SyncToolSpecification(listItemsTool(), this::listItems)
        );
    }

    private static Tool listLocationsTool() {
        return Tool.builder()
                .name(LIST_LOCATIONS)
                .title("List wardrobe locations")
                .description("Lists the places where the user keeps clothes and gear (e.g. Bergen, Spania, Fjellet). "
                        + "Call this first to get valid location names for list_items.")
                .inputSchema(Map.of("type", "object", "properties", Map.of()))
                .annotations(READ_ONLY)
                .build();
    }

    private static Tool listItemsTool() {
        return Tool.builder()
                .name(LIST_ITEMS)
                .title("List items at a location")
                .description("Lists the clothes and gear the user already has at one location, grouped by category. "
                        + "Use it when making a packing list: anything listed here is already at the destination "
                        + "and does not need to be packed.")
                .inputSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "location", Map.of(
                                        "type", "string",
                                        "description", "Location name as returned by list_locations (case-insensitive)."),
                                "category", Map.of(
                                        "type", "string",
                                        "description", "Optional: only return items in this category (case-insensitive).")),
                        "required", List.of("location")))
                .annotations(READ_ONLY)
                .build();
    }

    CallToolResult listLocations(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        List<LocationSummary> locations = locationService.listForUser(userId).stream()
                .map(l -> new LocationSummary(l.name(), l.type() == null ? null : l.type().name(), l.icon()))
                .toList();
        return success(locations);
    }

    CallToolResult listItems(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> locationName = stringArgument(request, "location");
        if (locationName.isEmpty()) {
            return error("Missing required argument 'location'.");
        }

        List<LocationResponse> locations = locationService.listForUser(userId);
        Optional<LocationResponse> location = locations.stream()
                .filter(l -> l.name() != null && l.name().trim().equalsIgnoreCase(locationName.get()))
                .findFirst();
        if (location.isEmpty()) {
            String known = locations.stream().map(LocationResponse::name).collect(Collectors.joining(", "));
            return error("Unknown location '" + locationName.get() + "'. Known locations: " + known + ".");
        }

        Optional<String> category = stringArgument(request, "category");
        Map<String, List<WardrobeItem>> itemsByCategory = inventoryItemService
                .listForLocation(userId, location.get().id()).stream()
                .filter(item -> category.isEmpty() || category.get().equalsIgnoreCase(item.category()))
                .collect(Collectors.groupingBy(
                        item -> item.category() == null ? "Uncategorized" : item.category(),
                        TreeMap::new,
                        Collectors.mapping(WardrobeMcpTools::toWardrobeItem, Collectors.toList())));

        int itemCount = itemsByCategory.values().stream().mapToInt(List::size).sum();
        return success(new LocationInventory(location.get().name(), itemCount, itemsByCategory));
    }

    private static WardrobeItem toWardrobeItem(InventoryItemResponse item) {
        return new WardrobeItem(item.name(), item.brand());
    }

    private static Optional<String> stringArgument(CallToolRequest request, String name) {
        Map<String, Object> arguments = request.arguments();
        if (arguments == null || !(arguments.get(name) instanceof String value) || value.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(value.trim());
    }

    private CallToolResult success(Object payload) {
        try {
            return CallToolResult.builder()
                    .addTextContent(objectMapper.writeValueAsString(payload))
                    .isError(false)
                    .build();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize MCP tool result", e);
        }
    }

    private static CallToolResult error(String message) {
        return CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    record LocationSummary(String name, String type, String icon) {
    }

    record WardrobeItem(String name, String brand) {
    }

    record LocationInventory(String location, int itemCount, Map<String, List<WardrobeItem>> itemsByCategory) {
    }
}
