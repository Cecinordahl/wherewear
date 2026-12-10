package com.wherewear.backend.mcp;

import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.service.CategoryService;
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

import static com.wherewear.backend.mcp.McpToolSupport.error;
import static com.wherewear.backend.mcp.McpToolSupport.findLocation;
import static com.wherewear.backend.mcp.McpToolSupport.objectSchema;
import static com.wherewear.backend.mcp.McpToolSupport.stringArgument;
import static com.wherewear.backend.mcp.McpToolSupport.stringProperty;
import static com.wherewear.backend.mcp.McpToolSupport.unknownLocation;

/**
 * Read-only MCP tools exposing what the user keeps at each location, so
 * Claude can build packing lists that skip what's already there.
 *
 * Thin adapter over the services: no business logic here, only argument
 * parsing and mapping to compact, photo-free responses (photoDataUrl is
 * base64 and would flood the model's context).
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
    private final CategoryService categoryService;
    private final McpToolSupport support;

    public WardrobeMcpTools(LocationService locationService, InventoryItemService inventoryItemService,
                            CategoryService categoryService, McpToolSupport support) {
        this.locationService = locationService;
        this.inventoryItemService = inventoryItemService;
        this.categoryService = categoryService;
        this.support = support;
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
                        + "Call this first to get valid location names for the other tools.")
                .inputSchema(objectSchema(Map.of(), List.of()))
                .annotations(READ_ONLY)
                .build();
    }

    private static Tool listItemsTool() {
        return Tool.builder()
                .name(LIST_ITEMS)
                .title("List items at a location")
                .description("Lists the clothes and gear the user already has at one location, grouped by category, "
                        + "plus the categories that location allows. Use it when making a packing list: anything "
                        + "listed here is already at the destination and does not need to be packed. Each item has "
                        + "an id for update_item, move_item and delete_item - never show ids to the user.")
                .inputSchema(objectSchema(Map.of(
                        "location", stringProperty("Location name as returned by list_locations (case-insensitive)."),
                        "category", stringProperty("Optional: only return items in this category (case-insensitive).")),
                        List.of("location")))
                .annotations(READ_ONLY)
                .build();
    }

    CallToolResult listLocations(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        List<LocationSummary> locations = locationService.listForUser(userId).stream()
                .map(l -> new LocationSummary(l.name(), l.type() == null ? null : l.type().name(), l.icon()))
                .toList();
        return support.success(locations);
    }

    CallToolResult listItems(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> locationName = stringArgument(request, "location");
        if (locationName.isEmpty()) {
            return error("Missing required argument 'location'.");
        }

        List<LocationResponse> locations = locationService.listForUser(userId);
        Optional<LocationResponse> location = findLocation(locations, locationName.get());
        if (location.isEmpty()) {
            return unknownLocation(locationName.get(), locations);
        }

        Optional<String> category = stringArgument(request, "category");
        Map<String, List<WardrobeItem>> itemsByCategory = inventoryItemService
                .listForLocation(userId, location.get().id()).stream()
                .filter(item -> category.isEmpty() || category.get().equalsIgnoreCase(item.category()))
                .collect(Collectors.groupingBy(
                        item -> item.category() == null ? "Uncategorized" : item.category(),
                        TreeMap::new,
                        Collectors.mapping(WardrobeMcpTools::toWardrobeItem, Collectors.toList())));

        List<String> categories = location.get().type() == null
                ? List.of()
                : categoryService.listForLocationType(userId, location.get().type());
        int itemCount = itemsByCategory.values().stream().mapToInt(List::size).sum();
        return support.success(new LocationInventory(location.get().name(), itemCount, categories, itemsByCategory));
    }

    private static WardrobeItem toWardrobeItem(InventoryItemResponse item) {
        return new WardrobeItem(item.id(), item.name(), item.brand());
    }

    record LocationSummary(String name, String type, String icon) {
    }

    record WardrobeItem(String id, String name, String brand) {
    }

    record LocationInventory(String location, int itemCount, List<String> categories,
                             Map<String, List<WardrobeItem>> itemsByCategory) {
    }
}
