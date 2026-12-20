package com.wherewear.backend.mcp;

import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.model.PackingCategory;
import com.wherewear.backend.model.PackingItem;
import com.wherewear.backend.model.PackingTrip;
import com.wherewear.backend.model.Season;
import com.wherewear.backend.service.InventoryItemService;
import com.wherewear.backend.service.LocationService;
import com.wherewear.backend.service.PackingListService;
import com.wherewear.backend.service.PackingListService.AddItemsResult;
import com.wherewear.backend.service.PackingListService.NewItem;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

import static com.wherewear.backend.mcp.McpToolSupport.error;
import static com.wherewear.backend.mcp.McpToolSupport.findLocation;
import static com.wherewear.backend.mcp.McpToolSupport.handlingServiceErrors;
import static com.wherewear.backend.mcp.McpToolSupport.hasArgument;
import static com.wherewear.backend.mcp.McpToolSupport.objectSchema;
import static com.wherewear.backend.mcp.McpToolSupport.stringArgument;
import static com.wherewear.backend.mcp.McpToolSupport.stringListArgument;
import static com.wherewear.backend.mcp.McpToolSupport.stringProperty;
import static com.wherewear.backend.mcp.McpToolSupport.unknownLocation;

/**
 * MCP tools for packing lists (one list = one PackingTrip: location + season
 * + optional date). Adapter only - ownership checks and persistence live in
 * PackingListService. This layer resolves the names Claude uses (location,
 * season) and validates arguments. Changes land in the same Firestore
 * documents the web app reads.
 */
@Component
public class PackingMcpTools {

    static final String LIST_PACKING_LISTS = "list_packing_lists";
    static final String CREATE_PACKING_LIST = "create_packing_list";
    static final String ADD_PACKING_ITEMS = "add_packing_items";
    static final String GET_PACKING_LIST = "get_packing_list";
    static final String UPDATE_PACKING_ITEM = "update_packing_item";
    static final String REMOVE_PACKING_ITEMS = "remove_packing_items";
    static final String RESET_PACKING_LIST = "reset_packing_list";
    static final String DELETE_PACKING_LIST = "delete_packing_list";

    static final int MAX_ITEMS_PER_CALL = 200;

    /** Display labels as in the app, in the app's order. */
    static final Map<Season, String> SEASON_LABELS = Map.of(
            Season.VINTER, "Vinter", Season.VAR, "Vår", Season.SOMMER, "Sommer", Season.HOST, "Høst");
    private static final String SEASON_CHOICES = "Vinter, Vår, Sommer, Høst";

    private static final ToolAnnotations READ_ONLY = ToolAnnotations.builder()
            .readOnlyHint(true).destructiveHint(false).idempotentHint(true).openWorldHint(false).build();
    private static final ToolAnnotations ADDITIVE = ToolAnnotations.builder()
            .readOnlyHint(false).destructiveHint(false).idempotentHint(false).openWorldHint(false).build();
    private static final ToolAnnotations MODIFYING = ToolAnnotations.builder()
            .readOnlyHint(false).destructiveHint(false).idempotentHint(true).openWorldHint(false).build();
    private static final ToolAnnotations DESTRUCTIVE = ToolAnnotations.builder()
            .readOnlyHint(false).destructiveHint(true).idempotentHint(true).openWorldHint(false).build();

    private static final String LIST_ID_DESCRIPTION =
            "Packing list id from list_packing_lists or create_packing_list. Internal - never show it to the user.";
    private static final String ID_NOTE = " Ids in the result are internal: use them in later calls, never show them to the user.";

    private final LocationService locationService;
    private final InventoryItemService inventoryItemService;
    private final PackingListService packingListService;
    private final McpToolSupport support;

    public PackingMcpTools(LocationService locationService, InventoryItemService inventoryItemService,
                           PackingListService packingListService, McpToolSupport support) {
        this.locationService = locationService;
        this.inventoryItemService = inventoryItemService;
        this.packingListService = packingListService;
        this.support = support;
    }

    public List<SyncToolSpecification> toolSpecifications() {
        return List.of(
                spec(listPackingListsTool(), this::listPackingLists),
                spec(createPackingListTool(), this::createPackingList),
                spec(addPackingItemsTool(), this::addPackingItems),
                spec(getPackingListTool(), this::getPackingList),
                spec(updatePackingItemTool(), this::updatePackingItem),
                spec(removePackingItemsTool(), this::removePackingItems),
                spec(resetPackingListTool(), this::resetPackingList),
                spec(deletePackingListTool(), this::deletePackingList)
        );
    }

    private static SyncToolSpecification spec(Tool tool,
                                              BiFunction<McpTransportContext, CallToolRequest, CallToolResult> handler) {
        return new SyncToolSpecification(tool, (ctx, req) -> handlingServiceErrors(() -> handler.apply(ctx, req)));
    }

    // ---- tool definitions ----

    private static Tool listPackingListsTool() {
        return Tool.builder()
                .name(LIST_PACKING_LISTS)
                .title("List packing lists")
                .description("Lists the user's packing lists, optionally for one location and/or season. Each list "
                        + "belongs to a location and a season; date null means 'uten dato' (no date yet). Upcoming "
                        + "lists come first, then past ones." + ID_NOTE)
                .inputSchema(objectSchema(Map.of(
                        "location", stringProperty("Optional location name as returned by list_locations."),
                        "season", stringProperty("Optional season: " + SEASON_CHOICES + ".")),
                        List.of()))
                .annotations(READ_ONLY)
                .build();
    }

    private static Tool createPackingListTool() {
        return Tool.builder()
                .name(CREATE_PACKING_LIST)
                .title("Create a packing list")
                .description("Creates a new, empty packing list for a location and season, e.g. 'Hytto · Vinter'. "
                        + "Check list_packing_lists first - there may already be one to reuse. Fill it with "
                        + "add_packing_items." + ID_NOTE)
                .inputSchema(objectSchema(Map.of(
                        "location", stringProperty("Location name as returned by list_locations."),
                        "season", stringProperty("Season: " + SEASON_CHOICES + "."),
                        "date", stringProperty("Optional trip date, YYYY-MM-DD. Leave out for 'uten dato'."),
                        "note", stringProperty("Optional note shown above the list, e.g. 'Vanne blomster før avreise'.")),
                        List.of("location", "season")))
                .annotations(ADDITIVE)
                .build();
    }

    private static Tool addPackingItemsTool() {
        Map<String, Object> itemSchema = objectSchema(Map.of(
                "category", stringProperty("Category, e.g. 'Undertøy'. Created if the list doesn't have it."),
                "name", stringProperty("Short Norwegian item name, e.g. 'Ullsokker'."),
                "quantity", Map.of("type", "integer", "minimum", 1, "description", "Optional count, e.g. 3."),
                "note", stringProperty("Optional short note, e.g. 'den blå'."),
                "item_id", stringProperty("Optional id of an existing item from list_items to link to. "
                        + "Internal - never show it to the user.")),
                List.of("category", "name"));
        return Tool.builder()
                .name(ADD_PACKING_ITEMS)
                .title("Add items to a packing list")
                .description("Adds many items to a packing list in one call. Categories are matched "
                        + "case-insensitively and created when missing. Items already on the list in the same "
                        + "category are skipped and reported. Before adding, call list_items for the location and "
                        + "only add what is not already there." + ID_NOTE)
                .inputSchema(objectSchema(Map.of(
                        "list_id", stringProperty(LIST_ID_DESCRIPTION),
                        "items", Map.of("type", "array", "minItems", 1, "maxItems", MAX_ITEMS_PER_CALL,
                                "items", itemSchema)),
                        List.of("list_id", "items")))
                .annotations(ADDITIVE)
                .build();
    }

    private static Tool getPackingListTool() {
        return Tool.builder()
                .name(GET_PACKING_LIST)
                .title("Get a packing list")
                .description("Returns one packing list with its categories and items, including whether each item "
                        + "is checked (packed)." + ID_NOTE)
                .inputSchema(objectSchema(Map.of("list_id", stringProperty(LIST_ID_DESCRIPTION)), List.of("list_id")))
                .annotations(READ_ONLY)
                .build();
    }

    private static Tool updatePackingItemTool() {
        return Tool.builder()
                .name(UPDATE_PACKING_ITEM)
                .title("Update a packing list item")
                .description("Changes one item on a packing list. Only the fields you send change. Send note as an "
                        + "empty string to remove it, and quantity 0 to remove the count.")
                .inputSchema(objectSchema(Map.of(
                        "id", stringProperty("Item id from get_packing_list or add_packing_items. "
                                + "Internal - never show it to the user."),
                        "name", stringProperty("New name."),
                        "quantity", Map.of("type", "integer", "minimum", 0, "description", "New count; 0 removes it."),
                        "note", stringProperty("New note, or empty string to remove it."),
                        "checked", Map.of("type", "boolean", "description", "true = packed, false = not packed.")),
                        List.of("id")))
                .annotations(MODIFYING)
                .build();
    }

    private static Tool removePackingItemsTool() {
        return Tool.builder()
                .name(REMOVE_PACKING_ITEMS)
                .title("Remove items from a packing list")
                .description("Removes items from packing lists by id. Only the list entries are removed - the "
                        + "user's inventory is not touched.")
                .inputSchema(objectSchema(Map.of(
                        "ids", Map.of("type", "array", "minItems", 1, "items", Map.of("type", "string"),
                                "description", "Item ids from get_packing_list. Internal - never show them to the user.")),
                        List.of("ids")))
                .annotations(DESTRUCTIVE)
                .build();
    }

    private static Tool resetPackingListTool() {
        return Tool.builder()
                .name(RESET_PACKING_LIST)
                .title("Uncheck all items on a packing list")
                .description("Removes every check mark on a packing list, so it can be packed again. Items, "
                        + "categories, date and note are kept.")
                .inputSchema(objectSchema(Map.of("list_id", stringProperty(LIST_ID_DESCRIPTION)), List.of("list_id")))
                .annotations(MODIFYING)
                .build();
    }

    private static Tool deletePackingListTool() {
        return Tool.builder()
                .name(DELETE_PACKING_LIST)
                .title("Delete a packing list")
                .description("Permanently deletes a whole packing list. Cannot be undone - you MUST confirm with the "
                        + "user first, naming the location, season and date of the list, and only call this after "
                        + "they say yes.")
                .inputSchema(objectSchema(Map.of("list_id", stringProperty(LIST_ID_DESCRIPTION)), List.of("list_id")))
                .annotations(DESTRUCTIVE)
                .build();
    }

    // ---- handlers ----

    CallToolResult listPackingLists(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        List<LocationResponse> locations = locationService.listForUser(userId);

        String locationId = null;
        Optional<String> locationName = stringArgument(request, "location");
        if (locationName.isPresent()) {
            Optional<LocationResponse> location = findLocation(locations, locationName.get());
            if (location.isEmpty()) {
                return unknownLocation(locationName.get(), locations);
            }
            locationId = location.get().id();
        }
        Season season = null;
        Optional<String> seasonName = stringArgument(request, "season");
        if (seasonName.isPresent()) {
            Optional<Season> parsed = parseSeason(seasonName.get());
            if (parsed.isEmpty()) {
                return unknownSeason(seasonName.get());
            }
            season = parsed.get();
        }

        LocalDate today = LocalDate.now(PackingListService.ZONE);
        List<ListSummary> lists = packingListService.findTrips(userId, locationId, season).stream()
                .map(t -> new ListSummary(t.getId(), locationNameOf(locations, t.getLocationId()),
                        SEASON_LABELS.get(t.getSeason()), t.getTripDate(), t.getNote(), isPast(t, today)))
                .toList();
        return support.success(new ListsResult(lists.size(), lists));
    }

    CallToolResult createPackingList(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> locationName = stringArgument(request, "location");
        Optional<String> seasonName = stringArgument(request, "season");
        if (locationName.isEmpty() || seasonName.isEmpty()) {
            return error("'location' and 'season' are required.");
        }
        List<LocationResponse> locations = locationService.listForUser(userId);
        Optional<LocationResponse> location = findLocation(locations, locationName.get());
        if (location.isEmpty()) {
            return unknownLocation(locationName.get(), locations);
        }
        Optional<Season> season = parseSeason(seasonName.get());
        if (season.isEmpty()) {
            return unknownSeason(seasonName.get());
        }
        Optional<String> date = stringArgument(request, "date");
        if (date.isPresent() && !isIsoDate(date.get())) {
            return error("Invalid date '" + date.get() + "'. Use YYYY-MM-DD, or leave it out for 'uten dato'.");
        }
        Optional<String> note = stringArgument(request, "note");
        if (note.isPresent() && note.get().length() > 2000) {
            return error("'note' is too long (max 2000 characters).");
        }

        PackingTrip trip = packingListService.createEmptyTrip(userId, location.get().id(), season.get(),
                date.orElse(null), note.orElse(null));
        return support.success(new CreatedList("created", trip.getId(), location.get().name(),
                SEASON_LABELS.get(season.get()), trip.getTripDate(), trip.getNote()));
    }

    CallToolResult addPackingItems(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> listId = stringArgument(request, "list_id");
        if (listId.isEmpty()) {
            return error("Missing required argument 'list_id'.");
        }
        if (request.arguments() == null || !(request.arguments().get("items") instanceof List<?> rawItems)
                || rawItems.isEmpty()) {
            return error("'items' must be a non-empty list of {category, name, quantity?, note?, item_id?}.");
        }
        if (rawItems.size() > MAX_ITEMS_PER_CALL) {
            return error("Too many items in one call (max " + MAX_ITEMS_PER_CALL + "). Split them into several calls.");
        }

        List<NewItem> items = new ArrayList<>();
        for (int i = 0; i < rawItems.size(); i++) {
            if (!(rawItems.get(i) instanceof Map<?, ?> raw)) {
                return error("items[" + i + "] must be an object with 'category' and 'name'.");
            }
            String category = textField(raw, "category");
            String name = textField(raw, "name");
            if (category == null || name == null) {
                return error("items[" + i + "] needs both 'category' and 'name'.");
            }
            Integer quantity = null;
            if (raw.get("quantity") != null) {
                Optional<Integer> parsed = positiveInt(raw.get("quantity"));
                if (parsed.isEmpty()) {
                    return error("items[" + i + "].quantity must be a whole number of at least 1.");
                }
                quantity = parsed.get();
            }
            String itemId = textField(raw, "item_id");
            if (itemId != null && !ownsInventoryItem(userId, itemId)) {
                return error("items[" + i + "].item_id doesn't match any of the user's items. "
                        + "Use an id from list_items, or leave it out.");
            }
            items.add(new NewItem(category, name, quantity, textField(raw, "note"), itemId));
        }

        AddItemsResult result = packingListService.addItems(userId, listId.get(), items);
        List<ItemView> added = result.added().stream()
                .map(item -> toItemView(item, categoryOf(result.trip(), item)))
                .toList();
        List<String> skipped = result.skipped().stream()
                .map(s -> s.category() + ": " + s.name())
                .toList();
        return support.success(new AddedResult(added.size(), added, skipped.size(), skipped,
                skipped.isEmpty() ? null : "Skipped items were already on the list in that category."));
    }

    CallToolResult getPackingList(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> listId = stringArgument(request, "list_id");
        if (listId.isEmpty()) {
            return error("Missing required argument 'list_id'.");
        }
        PackingTrip trip = packingListService.getTrip(userId, listId.get());
        return support.success(toListView(trip, locationService.listForUser(userId)));
    }

    CallToolResult updatePackingItem(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> id = stringArgument(request, "id");
        if (id.isEmpty()) {
            return error("Missing required argument 'id'.");
        }
        Map<String, Object> args = request.arguments();
        Integer quantity = null;
        if (args.get("quantity") != null) {
            Optional<Integer> parsed = nonNegativeInt(args.get("quantity"));
            if (parsed.isEmpty()) {
                return error("'quantity' must be a whole number (0 removes it).");
            }
            quantity = parsed.get();
        }
        Boolean checked = null;
        if (args.get("checked") != null) {
            if (!(args.get("checked") instanceof Boolean b)) {
                return error("'checked' must be true or false.");
            }
            checked = b;
        }
        String name = stringArgument(request, "name").orElse(null);
        // Absent note = keep; empty string = clear.
        String note = hasArgument(request, "note") ? stringArgument(request, "note").orElse("") : null;
        if (name == null && quantity == null && note == null && checked == null) {
            return error("Nothing to change: send at least one of 'name', 'quantity', 'note' or 'checked'.");
        }

        PackingItem item = packingListService.updateItem(userId, id.get(), name, quantity, note, checked);
        return support.success(new UpdatedResult("updated", toItemView(item, null)));
    }

    CallToolResult removePackingItems(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        List<String> ids = stringListArgument(request, "ids");
        if (ids.isEmpty()) {
            return error("'ids' must be a non-empty list of item ids from get_packing_list.");
        }
        List<String> notFound = packingListService.removeItems(userId, ids);
        if (notFound.size() == ids.size()) {
            return error("None of the items were found. Call get_packing_list for current item ids.");
        }
        return support.success(new RemovedResult(ids.size() - notFound.size(), notFound));
    }

    CallToolResult resetPackingList(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> listId = stringArgument(request, "list_id");
        if (listId.isEmpty()) {
            return error("Missing required argument 'list_id'.");
        }
        PackingTrip trip = packingListService.clearChecks(userId, listId.get());
        int itemCount = trip.getCategories().stream().mapToInt(c -> c.getItems().size()).sum();
        return support.success(new ResetResult("unchecked", itemCount));
    }

    CallToolResult deletePackingList(McpTransportContext context, CallToolRequest request) {
        String userId = McpUserContext.requireUserId(context);
        Optional<String> listId = stringArgument(request, "list_id");
        if (listId.isEmpty()) {
            return error("Missing required argument 'list_id'.");
        }
        PackingTrip trip = packingListService.getTrip(userId, listId.get());
        String locationName = locationNameOf(locationService.listForUser(userId), trip.getLocationId());
        packingListService.deleteTrip(userId, trip.getId());
        return support.success(new DeletedResult("deleted", locationName, SEASON_LABELS.get(trip.getSeason()),
                trip.getTripDate()));
    }

    // ---- helpers ----

    /** Accepts the app's labels (Vinter, Vår, Sommer, Høst) and the ASCII enum names (VAR, HOST), any case. */
    static Optional<Season> parseSeason(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (Map.Entry<Season, String> entry : SEASON_LABELS.entrySet()) {
            if (entry.getValue().toLowerCase(Locale.ROOT).equals(normalized)
                    || entry.getKey().name().toLowerCase(Locale.ROOT).equals(normalized)) {
                return Optional.of(entry.getKey());
            }
        }
        return Optional.empty();
    }

    private static CallToolResult unknownSeason(String value) {
        return error("Unknown season '" + value + "'. Valid seasons: " + SEASON_CHOICES + ".");
    }

    private boolean ownsInventoryItem(String userId, String itemId) {
        try {
            inventoryItemService.get(userId, itemId);
            return true;
        } catch (ResponseStatusException e) {
            return false;
        }
    }

    private static boolean isIsoDate(String value) {
        if (!value.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return false;
        }
        try {
            LocalDate.parse(value);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private static boolean isPast(PackingTrip trip, LocalDate today) {
        return trip.getTripDate() != null && LocalDate.parse(trip.getTripDate()).isBefore(today);
    }

    private static String textField(Map<?, ?> raw, String key) {
        return raw.get(key) instanceof String s && !s.isBlank() ? s.trim() : null;
    }

    private static Optional<Integer> positiveInt(Object value) {
        return nonNegativeInt(value).filter(n -> n >= 1);
    }

    private static Optional<Integer> nonNegativeInt(Object value) {
        if (value instanceof Number n && n.doubleValue() == Math.floor(n.doubleValue())
                && n.longValue() >= 0 && n.longValue() <= 10_000) {
            return Optional.of(n.intValue());
        }
        return Optional.empty();
    }

    private static String locationNameOf(List<LocationResponse> locations, String locationId) {
        return locations.stream()
                .filter(l -> l.id().equals(locationId))
                .map(LocationResponse::name)
                .findFirst()
                .orElse("(ukjent sted)");
    }

    private static String categoryOf(PackingTrip trip, PackingItem item) {
        return trip.getCategories().stream()
                .filter(c -> c.getItems().contains(item))
                .map(PackingCategory::getCategory)
                .findFirst()
                .orElse(null);
    }

    private static ListView toListView(PackingTrip trip, List<LocationResponse> locations) {
        List<CategoryView> categories = trip.getCategories().stream()
                .map(c -> new CategoryView(c.getCategory(),
                        c.getItems().stream().map(i -> toItemView(i, null)).toList()))
                .toList();
        int total = categories.stream().mapToInt(c -> c.items().size()).sum();
        int checked = (int) categories.stream().flatMap(c -> c.items().stream()).filter(ItemView::checked).count();
        return new ListView(trip.getId(), locationNameOf(locations, trip.getLocationId()),
                SEASON_LABELS.get(trip.getSeason()), trip.getTripDate(), trip.getNote(),
                isPast(trip, LocalDate.now(PackingListService.ZONE)), total, checked, categories);
    }

    private static ItemView toItemView(PackingItem item, String category) {
        return new ItemView(item.getId(), category, item.getName(), item.getQuantity(), item.getNote(),
                item.isChecked(), item.getSourceInventoryItemId());
    }

    // ---- result shapes (serialized to JSON for Claude) ----

    record ListSummary(String id, String location, String season, String date, String note, boolean past) {
    }

    record ListsResult(int count, List<ListSummary> lists) {
    }

    record CreatedList(String result, String id, String location, String season, String date, String note) {
    }

    record ItemView(String id, String category, String name, Integer quantity, String note, boolean checked,
                    String item_id) {
    }

    record AddedResult(int addedCount, List<ItemView> added, int skippedCount, List<String> skipped, String hint) {
    }

    record CategoryView(String category, List<ItemView> items) {
    }

    record ListView(String id, String location, String season, String date, String note, boolean past,
                    int itemCount, int checkedCount, List<CategoryView> categories) {
    }

    record UpdatedResult(String result, ItemView item) {
    }

    record RemovedResult(int removedCount, List<String> notFound) {
    }

    record ResetResult(String result, int itemCount) {
    }

    record DeletedResult(String result, String location, String season, String date) {
    }
}
