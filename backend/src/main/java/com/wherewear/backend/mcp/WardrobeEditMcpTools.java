package com.wherewear.backend.mcp;

import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemRequest;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemUpdateRequest;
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

import static com.wherewear.backend.mcp.McpToolSupport.error;
import static com.wherewear.backend.mcp.McpToolSupport.findCategory;
import static com.wherewear.backend.mcp.McpToolSupport.findLocation;
import static com.wherewear.backend.mcp.McpToolSupport.handlingServiceErrors;
import static com.wherewear.backend.mcp.McpToolSupport.hasArgument;
import static com.wherewear.backend.mcp.McpToolSupport.objectSchema;
import static com.wherewear.backend.mcp.McpToolSupport.stringArgument;
import static com.wherewear.backend.mcp.McpToolSupport.stringProperty;
import static com.wherewear.backend.mcp.McpToolSupport.unknownCategory;
import static com.wherewear.backend.mcp.McpToolSupport.unknownLocation;

/**
 * MCP tools that change the user's inventory: add, update, move, delete.
 *
 * Adapter only - ownership checks live in InventoryItemService. What this
 * layer adds is resolving the names Claude uses (location, category) to the
 * user's own entities, and rejecting categories the location doesn't have
 * rather than silently creating new ones from model output.
 */
@Component
public class WardrobeEditMcpTools {

    static final String ADD_ITEM = "add_item";
    static final String UPDATE_ITEM = "update_item";
    static final String MOVE_ITEM = "move_item";
    static final String DELETE_ITEM = "delete_item";

    private static final ToolAnnotations ADDITIVE = ToolAnnotations.builder()
            .readOnlyHint(false).destructiveHint(false).idempotentHint(false).openWorldHint(false).build();
    private static final ToolAnnotations MODIFYING = ToolAnnotations.builder()
            .readOnlyHint(false).destructiveHint(false).idempotentHint(true).openWorldHint(false).build();
    private static final ToolAnnotations DESTRUCTIVE = ToolAnnotations.builder()
            .readOnlyHint(false).destructiveHint(true).idempotentHint(true).openWorldHint(false).build();

    private static final String ITEM_ID_DESCRIPTION = "Item id from list_items. Never show it to the user.";

    private final LocationService locationService;
    private final InventoryItemService inventoryItemService;
    private final CategoryService categoryService;
    private final McpToolSupport support;

    public WardrobeEditMcpTools(LocationService locationService, InventoryItemService inventoryItemService,
                                CategoryService categoryService, McpToolSupport support) {
        this.locationService = locationService;
        this.inventoryItemService = inventoryItemService;
        this.categoryService = categoryService;
        this.support = support;
    }

    public List<SyncToolSpecification> toolSpecifications() {
        return List.of(
                new SyncToolSpecification(addItemTool(), (ctx, req) -> handlingServiceErrors(() -> addItem(ctx, req))),
                new SyncToolSpecification(updateItemTool(), (ctx, req) -> handlingServiceErrors(() -> updateItem(ctx, req))),
                new SyncToolSpecification(moveItemTool(), (ctx, req) -> handlingServiceErrors(() -> moveItem(ctx, req))),
                new SyncToolSpecification(deleteItemTool(), (ctx, req) -> handlingServiceErrors(() -> deleteItem(ctx, req)))
        );
    }

    // ---- tool definitions ----

    private static Tool addItemTool() {
        return Tool.builder()
                .name(ADD_ITEM)
                .title("Add item to a location")
                .description("Adds a clothing or gear item to one of the user's locations. The category must be one "
                        + "of the location's categories (list_items returns them). Check list_items first so you "
                        + "don't add a duplicate.")
                .inputSchema(objectSchema(Map.of(
                        "location", stringProperty("Location name as returned by list_locations."),
                        "category", stringProperty("One of the location's categories."),
                        "name", stringProperty("Short Norwegian item name, e.g. 'Regnjakke' or 'Svart strikkegenser'."),
                        "brand", stringProperty("Optional brand, e.g. 'Hoka'.")),
                        List.of("location", "category", "name")))
                .annotations(ADDITIVE)
                .build();
    }

    private static Tool updateItemTool() {
        return Tool.builder()
                .name(UPDATE_ITEM)
                .title("Update an item")
                .description("Changes an item's name, category and/or brand. Only the fields you send change. "
                        + "Send brand as an empty string to remove it. To change location, use move_item.")
                .inputSchema(objectSchema(Map.of(
                        "item_id", stringProperty(ITEM_ID_DESCRIPTION),
                        "name", stringProperty("New name."),
                        "category", stringProperty("New category - one of the item's location's categories."),
                        "brand", stringProperty("New brand, or empty string to remove it.")),
                        List.of("item_id")))
                .annotations(MODIFYING)
                .build();
    }

    private static Tool moveItemTool() {
        return Tool.builder()
                .name(MOVE_ITEM)
                .title("Move an item to another location")
                .description("Moves an item to another of the user's locations. Locations of different types have "
                        + "different categories; if the item's category doesn't exist at the target, pass a "
                        + "category that does.")
                .inputSchema(objectSchema(Map.of(
                        "item_id", stringProperty(ITEM_ID_DESCRIPTION),
                        "to_location", stringProperty("Target location name as returned by list_locations."),
                        "category", stringProperty("Optional: category at the target. Defaults to the current one.")),
                        List.of("item_id", "to_location")))
                .annotations(MODIFYING)
                .build();
    }

    private static Tool deleteItemTool() {
        return Tool.builder()
                .name(DELETE_ITEM)
                .title("Delete an item")
                .description("Permanently deletes an item from the user's inventory. Cannot be undone - confirm "
                        + "with the user first, naming the item and its location.")
                .inputSchema(objectSchema(Map.of("item_id", stringProperty(ITEM_ID_DESCRIPTION)), List.of("item_id")))
                .annotations(DESTRUCTIVE)
                .build();
    }

    // ---- handlers ----

    CallToolResult addItem(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> locationName = stringArgument(request, "location");
        Optional<String> category = stringArgument(request, "category");
        Optional<String> name = stringArgument(request, "name");
        if (locationName.isEmpty() || category.isEmpty() || name.isEmpty()) {
            return error("'location', 'category' and 'name' are required.");
        }

        List<LocationResponse> locations = locationService.listForUser(userId);
        Optional<LocationResponse> location = findLocation(locations, locationName.get());
        if (location.isEmpty()) {
            return unknownLocation(locationName.get(), locations);
        }
        List<String> validCategories = categoriesAt(userId, location.get());
        Optional<String> canonicalCategory = findCategory(validCategories, category.get());
        if (canonicalCategory.isEmpty()) {
            return unknownCategory(category.get(), location.get().name(), validCategories);
        }

        InventoryItemResponse created = inventoryItemService.create(userId, new InventoryItemRequest(
                location.get().id(), canonicalCategory.get(), name.get(),
                stringArgument(request, "brand").orElse(null), null));
        return support.success(new ItemResult("added", toChangedItem(created, location.get().name())));
    }

    CallToolResult updateItem(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> itemId = stringArgument(request, "item_id");
        if (itemId.isEmpty()) {
            return error("Missing required argument 'item_id'.");
        }
        InventoryItemResponse existing = inventoryItemService.get(userId, itemId.get());
        LocationResponse location = locationOf(userId, existing);

        String category = existing.category();
        Optional<String> requestedCategory = stringArgument(request, "category");
        if (requestedCategory.isPresent()) {
            List<String> validCategories = categoriesAt(userId, location);
            Optional<String> canonical = findCategory(validCategories, requestedCategory.get());
            if (canonical.isEmpty()) {
                return unknownCategory(requestedCategory.get(), location.name(), validCategories);
            }
            category = canonical.get();
        }
        String name = stringArgument(request, "name").orElse(existing.name());
        // Absent brand = keep; empty string = clear.
        String brand = hasArgument(request, "brand")
                ? stringArgument(request, "brand").orElse(null)
                : existing.brand();

        InventoryItemResponse updated = inventoryItemService.update(userId, existing.id(),
                new InventoryItemUpdateRequest(category, name, brand));
        return support.success(new ItemResult("updated", toChangedItem(updated, location.name())));
    }

    CallToolResult moveItem(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> itemId = stringArgument(request, "item_id");
        Optional<String> targetName = stringArgument(request, "to_location");
        if (itemId.isEmpty() || targetName.isEmpty()) {
            return error("'item_id' and 'to_location' are required.");
        }
        InventoryItemResponse existing = inventoryItemService.get(userId, itemId.get());

        List<LocationResponse> locations = locationService.listForUser(userId);
        Optional<LocationResponse> target = findLocation(locations, targetName.get());
        if (target.isEmpty()) {
            return unknownLocation(targetName.get(), locations);
        }
        if (target.get().id().equals(existing.locationId())) {
            return error("The item is already at " + target.get().name() + ".");
        }

        String requestedCategory = stringArgument(request, "category").orElse(existing.category());
        List<String> validCategories = categoriesAt(userId, target.get());
        Optional<String> category = findCategory(validCategories, requestedCategory);
        if (category.isEmpty()) {
            return unknownCategory(requestedCategory, target.get().name(), validCategories);
        }

        InventoryItemResponse moved = inventoryItemService.move(userId, existing.id(), target.get().id(), category.get());
        return support.success(new ItemResult("moved", toChangedItem(moved, target.get().name())));
    }

    CallToolResult deleteItem(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> itemId = stringArgument(request, "item_id");
        if (itemId.isEmpty()) {
            return error("Missing required argument 'item_id'.");
        }
        InventoryItemResponse existing = inventoryItemService.get(userId, itemId.get());
        LocationResponse location = locationOf(userId, existing);
        inventoryItemService.delete(userId, existing.id());
        return support.success(new ItemResult("deleted", toChangedItem(existing, location.name())));
    }

    // ---- helpers ----

    private List<String> categoriesAt(String userId, LocationResponse location) {
        return location.type() == null ? List.of() : categoryService.listForLocationType(userId, location.type());
    }

    private LocationResponse locationOf(String userId, InventoryItemResponse item) {
        return locationService.listForUser(userId).stream()
                .filter(l -> l.id().equals(item.locationId()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Item's location not found for its owner"));
    }

    private static ChangedItem toChangedItem(InventoryItemResponse item, String locationName) {
        return new ChangedItem(item.id(), item.name(), item.brand(), item.category(), locationName);
    }

    record ChangedItem(String id, String name, String brand, String category, String location) {
    }

    record ItemResult(String result, ChangedItem item) {
    }
}
