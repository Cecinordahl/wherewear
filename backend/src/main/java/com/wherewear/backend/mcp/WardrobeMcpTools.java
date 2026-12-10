package com.wherewear.backend.mcp;

import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.semanticsearch.SemanticSearchService;
import com.wherewear.backend.service.CategoryService;
import com.wherewear.backend.service.InventoryItemService;
import com.wherewear.backend.service.LocationService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Content;
import io.modelcontextprotocol.spec.McpSchema.ImageContent;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static com.wherewear.backend.mcp.McpToolSupport.error;
import static com.wherewear.backend.mcp.McpToolSupport.JPEG_DATA_URL_PREFIX;
import static com.wherewear.backend.mcp.McpToolSupport.findLocation;
import static com.wherewear.backend.mcp.McpToolSupport.hasJpegPhoto;
import static com.wherewear.backend.mcp.McpToolSupport.objectSchema;
import static com.wherewear.backend.mcp.McpToolSupport.stringArgument;
import static com.wherewear.backend.mcp.McpToolSupport.stringListArgument;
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
    static final String GET_ITEM_PHOTOS = "get_item_photos";
    static final String SEARCH_ITEMS = "search_items";
    static final int MAX_PHOTOS_PER_CALL = 6;

    private static final ToolAnnotations READ_ONLY = ToolAnnotations.builder()
            .readOnlyHint(true)
            .destructiveHint(false)
            .idempotentHint(true)
            .openWorldHint(false)
            .build();

    private final LocationService locationService;
    private final InventoryItemService inventoryItemService;
    private final CategoryService categoryService;
    private final SemanticSearchService semanticSearchService;
    private final McpToolSupport support;

    public WardrobeMcpTools(LocationService locationService, InventoryItemService inventoryItemService,
                            CategoryService categoryService, SemanticSearchService semanticSearchService,
                            McpToolSupport support) {
        this.locationService = locationService;
        this.inventoryItemService = inventoryItemService;
        this.categoryService = categoryService;
        this.semanticSearchService = semanticSearchService;
        this.support = support;
    }

    public List<SyncToolSpecification> toolSpecifications() {
        return List.of(
                new SyncToolSpecification(listLocationsTool(), this::listLocations),
                new SyncToolSpecification(listItemsTool(), this::listItems),
                new SyncToolSpecification(getItemPhotosTool(), this::getItemPhotos),
                new SyncToolSpecification(searchItemsTool(),
                        (ctx, req) -> McpToolSupport.handlingServiceErrors(() -> searchItems(ctx, req)))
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
                        + "an id for get_item_photos, update_item, move_item and delete_item - never show ids to "
                        + "the user - and hasPhoto, telling whether get_item_photos can show it.")
                .inputSchema(objectSchema(Map.of(
                        "location", stringProperty("Location name as returned by list_locations (case-insensitive)."),
                        "category", stringProperty("Optional: only return items in this category (case-insensitive).")),
                        List.of("location")))
                .annotations(READ_ONLY)
                .build();
    }

    private static Tool getItemPhotosTool() {
        return Tool.builder()
                .name(GET_ITEM_PHOTOS)
                .title("Show item photos")
                .description("Returns the photos of up to " + MAX_PHOTOS_PER_CALL + " items so you can see them - "
                        + "e.g. to suggest outfits that go together, or to tell similar items apart. Only items "
                        + "with hasPhoto true (from list_items) have one. Each photo is preceded by a line naming "
                        + "the item.")
                .inputSchema(objectSchema(Map.of(
                        "item_ids", Map.of(
                                "type", "array",
                                "items", Map.of("type", "string"),
                                "minItems", 1,
                                "maxItems", MAX_PHOTOS_PER_CALL,
                                "description", "Item ids from list_items. Never show them to the user.")),
                        List.of("item_ids")))
                .annotations(READ_ONLY)
                .build();
    }

    private static Tool searchItemsTool() {
        return Tool.builder()
                .name(SEARCH_ITEMS)
                .title("Search items by meaning")
                .description("Semantic search across all the user's items (or one location): finds items by what "
                        + "they are, not exact names - e.g. \"noe varmt og pent\", \"regntøy\", \"ting til trening "
                        + "på hytta\". Norwegian or English. Returns the best matches with a similarity score "
                        + "(0-1, higher is closer; below ~0.5 is usually unrelated). Use list_items instead when the "
                        + "user wants everything at a place.")
                .inputSchema(objectSchema(Map.of(
                        "query", stringProperty("What to look for, in natural language."),
                        "location", stringProperty("Optional: only search this location (name from list_locations)."),
                        "limit", Map.of("type", "integer", "minimum", 1, "maximum", SemanticSearchService.MAX_LIMIT,
                                "description", "Max results, default 10.")),
                        List.of("query")))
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

    CallToolResult getItemPhotos(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        List<String> itemIds = stringListArgument(request, "item_ids");
        if (itemIds.isEmpty()) {
            return error("Missing required argument 'item_ids'.");
        }
        if (itemIds.size() > MAX_PHOTOS_PER_CALL) {
            return error("At most " + MAX_PHOTOS_PER_CALL + " photos per call - split into several calls.");
        }

        List<Content> content = new ArrayList<>();
        for (String itemId : itemIds) {
            Optional<InventoryItemResponse> item = findOwnedItem(userId, itemId);
            if (item.isEmpty()) {
                content.add(new TextContent("Item " + itemId + ": not found."));
            } else if (!hasJpegPhoto(item.get())) {
                content.add(new TextContent(describe(item.get()) + ": no photo."));
            } else {
                content.add(new TextContent(describe(item.get()) + ":"));
                content.add(new ImageContent(null,
                        item.get().photoDataUrl().substring(JPEG_DATA_URL_PREFIX.length()), "image/jpeg"));
            }
        }
        return CallToolResult.builder().content(content).isError(false).build();
    }

    CallToolResult searchItems(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> query = stringArgument(request, "query");
        if (query.isEmpty()) {
            return error("Missing required argument 'query'.");
        }

        String locationId = null;
        Optional<String> locationName = stringArgument(request, "location");
        if (locationName.isPresent()) {
            List<LocationResponse> locations = locationService.listForUser(userId);
            Optional<LocationResponse> location = findLocation(locations, locationName.get());
            if (location.isEmpty()) {
                return unknownLocation(locationName.get(), locations);
            }
            locationId = location.get().id();
        }

        int limit = request.arguments().get("limit") instanceof Number n ? n.intValue() : 10;
        List<SearchHit> hits = semanticSearchService.search(userId, query.get(), locationId, limit).stream()
                .map(hit -> new SearchHit(hit.item().getId(), hit.item().getName(), hit.item().getBrand(),
                        hit.item().getCategory(), hit.locationName(),
                        Math.round(hit.score() * 1000) / 1000.0, hit.item().getPhotoDataUrl() != null
                                && hit.item().getPhotoDataUrl().startsWith(JPEG_DATA_URL_PREFIX)))
                .toList();
        return support.success(new SearchResult(query.get(), hits));
    }

    /** One missing or foreign id shouldn't fail the whole batch - report it per item instead. */
    private Optional<InventoryItemResponse> findOwnedItem(String userId, String itemId) {
        try {
            return Optional.of(inventoryItemService.get(userId, itemId));
        } catch (ResponseStatusException e) {
            return Optional.empty();
        }
    }



    private static String describe(InventoryItemResponse item) {
        String brand = item.brand() == null ? "" : " (" + item.brand() + ")";
        return item.name() + brand + " - " + item.category();
    }

    private static WardrobeItem toWardrobeItem(InventoryItemResponse item) {
        return new WardrobeItem(item.id(), item.name(), item.brand(), hasJpegPhoto(item));
    }

    record SearchHit(String id, String name, String brand, String category, String location, double score,
                     boolean hasPhoto) {
    }

    record SearchResult(String query, List<SearchHit> hits) {
    }

    record LocationSummary(String name, String type, String icon) {
    }

    record WardrobeItem(String id, String name, String brand, boolean hasPhoto) {
    }

    record LocationInventory(String location, int itemCount, List<String> categories,
                             Map<String, List<WardrobeItem>> itemsByCategory) {
    }
}
