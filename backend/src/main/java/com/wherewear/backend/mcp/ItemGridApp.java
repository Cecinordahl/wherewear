package com.wherewear.backend.mcp;

import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.service.InventoryItemService;
import com.wherewear.backend.service.LocationService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncResourceSpecification;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.Resource;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.wherewear.backend.mcp.McpToolSupport.error;
import static com.wherewear.backend.mcp.McpToolSupport.findLocation;
import static com.wherewear.backend.mcp.McpToolSupport.hasJpegPhoto;
import static com.wherewear.backend.mcp.McpToolSupport.objectSchema;
import static com.wherewear.backend.mcp.McpToolSupport.stringArgument;
import static com.wherewear.backend.mcp.McpToolSupport.stringListArgument;
import static com.wherewear.backend.mcp.McpToolSupport.stringProperty;
import static com.wherewear.backend.mcp.McpToolSupport.unknownLocation;

/**
 * MCP App (io.modelcontextprotocol/ui, spec 2026-01-26): an interactive photo
 * grid of a location's items, rendered by Claude in a sandboxed iframe.
 *
 * Two tools, deliberately split:
 * - show_items (model + app): returns the item list WITHOUT photos, so the
 *   model's context stays small. Its _meta.ui.resourceUri tells the host to
 *   render the grid with the result.
 * - get_item_thumbnails (app only): the grid fetches photos itself, in
 *   batches. Hidden from the model via _meta.ui.visibility.
 *
 * Hosts without MCP Apps support just see show_items' text summary.
 *
 * The view (resources/mcp-apps/item-grid.html) is GENERATED from mcp-app/src
 * by mcp-app/build.mjs, which bundles the official ext-apps SDK inline.
 */
@Component
public class ItemGridApp {

    static final String RESOURCE_URI = "ui://wherewear/item-grid.html";
    static final String APP_MIME_TYPE = "text/html;profile=mcp-app";
    static final String EXTENSION_ID = "io.modelcontextprotocol/ui";
    /** Deprecated flat key; the official SDK still emits it next to _meta.ui for older hosts. */
    static final String LEGACY_RESOURCE_URI_KEY = "ui/resourceUri";

    static final String SHOW_ITEMS = "show_items";
    static final String GET_ITEM_THUMBNAILS = "get_item_thumbnails";
    static final int MAX_THUMBNAILS_PER_CALL = 6;

    private static final ToolAnnotations READ_ONLY = ToolAnnotations.builder()
            .readOnlyHint(true).destructiveHint(false).idempotentHint(true).openWorldHint(false).build();

    private final LocationService locationService;
    private final InventoryItemService inventoryItemService;
    private final McpToolSupport support;
    private final String html;

    public ItemGridApp(LocationService locationService, InventoryItemService inventoryItemService,
                       McpToolSupport support) {
        this.locationService = locationService;
        this.inventoryItemService = inventoryItemService;
        this.support = support;
        this.html = loadHtml();
    }

    public List<SyncToolSpecification> toolSpecifications() {
        return List.of(
                new SyncToolSpecification(showItemsTool(), this::showItems),
                new SyncToolSpecification(thumbnailsTool(), this::getThumbnails)
        );
    }

    public SyncResourceSpecification resourceSpecification() {
        Resource resource = Resource.builder()
                .uri(RESOURCE_URI)
                .name("item_grid")
                .title("WhereWear item grid")
                .description("Interactive photo grid of the items at one location.")
                .mimeType(APP_MIME_TYPE)
                .build();
        return new SyncResourceSpecification(resource, (context, request) -> new ReadResourceResult(List.of(
                new TextResourceContents(RESOURCE_URI, APP_MIME_TYPE, html,
                        // No external domains needed: photos are data: URLs, which
                        // the spec's default CSP (img-src 'self' data:) allows.
                        Map.of("ui", Map.of("prefersBorder", true)))), null));
    }

    /** Server-side half of the extension negotiation (SEP-1724). */
    public static Map<String, Map<String, Object>> extensionCapability() {
        return Map.of(EXTENSION_ID, Map.of("mimeTypes", List.of(APP_MIME_TYPE)));
    }

    // ---- tools ----

    private static Tool showItemsTool() {
        return Tool.builder()
                .name(SHOW_ITEMS)
                .title("Show items as photo grid")
                .description("Shows the user an interactive photo grid of what they have at one location, "
                        + "filterable by category. Use when the user wants to SEE their things (\"vis meg hva "
                        + "jeg har i Bergen\"). For packing lists or answering questions, use list_items instead.")
                .inputSchema(objectSchema(Map.of(
                        "location", stringProperty("Location name as returned by list_locations (case-insensitive).")),
                        List.of("location")))
                .annotations(READ_ONLY)
                .meta(Map.of(
                        "ui", Map.of("resourceUri", RESOURCE_URI),
                        LEGACY_RESOURCE_URI_KEY, RESOURCE_URI))
                .build();
    }

    private static Tool thumbnailsTool() {
        return Tool.builder()
                .name(GET_ITEM_THUMBNAILS)
                .title("Item thumbnails (grid only)")
                .description("Used by the item grid view to load photos. Not for the model.")
                .inputSchema(objectSchema(Map.of(
                        "item_ids", Map.of("type", "array", "items", Map.of("type", "string"),
                                "minItems", 1, "maxItems", MAX_THUMBNAILS_PER_CALL)),
                        List.of("item_ids")))
                .annotations(READ_ONLY)
                .meta(Map.of(
                        "ui", Map.of("resourceUri", RESOURCE_URI, "visibility", List.of("app")),
                        LEGACY_RESOURCE_URI_KEY, RESOURCE_URI))
                .build();
    }

    CallToolResult showItems(McpTransportContext context, CallToolRequest request) {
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

        List<GridItem> items = inventoryItemService.listForLocation(userId, location.get().id()).stream()
                .map(item -> new GridItem(item.id(), item.name(), item.brand(),
                        item.category() == null ? "Uncategorized" : item.category(), hasJpegPhoto(item)))
                .sorted(Comparator.comparing(GridItem::category).thenComparing(GridItem::name))
                .toList();

        long withPhotos = items.stream().filter(GridItem::hasPhoto).count();
        String summary = "Showing " + items.size() + " items at " + location.get().name()
                + " (" + withPhotos + " with photos) in an interactive grid.";
        return CallToolResult.builder()
                .addTextContent(summary)
                .structuredContent(new GridData(location.get().name(), items))
                .isError(false)
                .build();
    }

    CallToolResult getThumbnails(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        List<String> itemIds = stringListArgument(request, "item_ids");
        if (itemIds.isEmpty() || itemIds.size() > MAX_THUMBNAILS_PER_CALL) {
            return error("Pass 1-" + MAX_THUMBNAILS_PER_CALL + " item ids.");
        }
        Map<String, String> photos = new LinkedHashMap<>();
        for (String itemId : itemIds) {
            findOwnedItem(userId, itemId)
                    .filter(McpToolSupport::hasJpegPhoto)
                    .ifPresent(item -> photos.put(item.id(), item.photoDataUrl()));
        }
        return CallToolResult.builder()
                .addTextContent(photos.size() + " photos.")
                .structuredContent(Map.of("photos", photos))
                .isError(false)
                .build();
    }

    private Optional<InventoryItemResponse> findOwnedItem(String userId, String itemId) {
        try {
            return Optional.of(inventoryItemService.get(userId, itemId));
        } catch (ResponseStatusException e) {
            return Optional.empty();
        }
    }


    private static String loadHtml() {
        try {
            return new ClassPathResource("mcp-apps/item-grid.html").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Missing MCP App resource mcp-apps/item-grid.html", e);
        }
    }

    record GridItem(String id, String name, String brand, String category, boolean hasPhoto) {
    }

    record GridData(String location, List<GridItem> items) {
    }
}
