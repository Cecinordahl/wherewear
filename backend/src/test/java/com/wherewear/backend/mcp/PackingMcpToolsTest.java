package com.wherewear.backend.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.model.LocationType;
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
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpStatus.NOT_FOUND;

class PackingMcpToolsTest {

    private static final String USER = "uid-1";
    private static final McpTransportContext CONTEXT =
            McpTransportContext.create(Map.of(McpUserContext.USER_ID_ATTRIBUTE, USER));

    private static final LocationResponse HYTTO = new LocationResponse("loc-hytto", "Hytto", LocationType.CABIN, null);
    private static final LocationResponse SPANIA = new LocationResponse("loc-spania", "Spania", LocationType.FLIGHT, null);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final LocationService locationService = mock(LocationService.class);
    private final InventoryItemService inventoryItemService = mock(InventoryItemService.class);
    private final PackingListService packingListService = mock(PackingListService.class);
    private final PackingMcpTools tools = new PackingMcpTools(
            locationService, inventoryItemService, packingListService, new McpToolSupport(objectMapper));

    @BeforeEach
    void setUp() {
        when(locationService.listForUser(USER)).thenReturn(List.of(HYTTO, SPANIA));
    }

    // ---- seasons ----

    @Test
    void parsesAppLabelsAndEnumNamesCaseInsensitively() {
        assertThat(PackingMcpTools.parseSeason("Vinter")).contains(Season.VINTER);
        assertThat(PackingMcpTools.parseSeason("vår")).contains(Season.VAR);
        assertThat(PackingMcpTools.parseSeason("VAR")).contains(Season.VAR);
        assertThat(PackingMcpTools.parseSeason(" SOMMER ")).contains(Season.SOMMER);
        assertThat(PackingMcpTools.parseSeason("høst")).contains(Season.HOST);
        assertThat(PackingMcpTools.parseSeason("host")).contains(Season.HOST);
        assertThat(PackingMcpTools.parseSeason("Vinteren")).isEmpty();
    }

    // ---- list_packing_lists ----

    @Test
    void listFiltersByLocationAndSeasonAndUsesDisplayNames() throws Exception {
        when(packingListService.findTrips(USER, "loc-hytto", Season.VINTER))
                .thenReturn(List.of(trip("t1", "loc-hytto", Season.VINTER, null, "Ta med ved")));

        CallToolResult result = tools.listPackingLists(CONTEXT, request("location", "hytto", "season", "vinter"));

        assertThat(result.isError()).isFalse();
        JsonNode payload = json(result);
        assertThat(payload.get("count").asInt()).isEqualTo(1);
        JsonNode list = payload.at("/lists/0");
        assertThat(list.get("id").asText()).isEqualTo("t1");
        assertThat(list.get("location").asText()).isEqualTo("Hytto");
        assertThat(list.get("season").asText()).isEqualTo("Vinter");
        assertThat(list.get("date").isNull()).isTrue();
        assertThat(list.get("note").asText()).isEqualTo("Ta med ved");
    }

    @Test
    void listWithoutFiltersReturnsAll() {
        when(packingListService.findTrips(USER, null, null)).thenReturn(List.of());

        CallToolResult result = tools.listPackingLists(CONTEXT, request());

        assertThat(result.isError()).isFalse();
        verify(packingListService).findTrips(USER, null, null);
    }

    @Test
    void unknownLocationListsKnownOnes() {
        CallToolResult result = tools.listPackingLists(CONTEXT, request("location", "Oslo"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Unknown location 'Oslo'").contains("Hytto").contains("Spania");
    }

    @Test
    void unknownSeasonListsValidOnes() {
        CallToolResult result = tools.listPackingLists(CONTEXT, request("season", "Påske"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Unknown season 'Påske'").contains("Vinter, Vår, Sommer, Høst");
    }

    // ---- create_packing_list ----

    @Test
    void createResolvesNamesAndCreatesEmptyList() throws Exception {
        when(packingListService.createEmptyTrip(USER, "loc-hytto", Season.VINTER, "2027-02-14", "Vanne blomster"))
                .thenReturn(trip("new", "loc-hytto", Season.VINTER, "2027-02-14", "Vanne blomster"));

        CallToolResult result = tools.createPackingList(CONTEXT, request(
                "location", "HYTTO", "season", "Vinter", "date", "2027-02-14", "note", "Vanne blomster"));

        assertThat(result.isError()).isFalse();
        JsonNode payload = json(result);
        assertThat(payload.get("id").asText()).isEqualTo("new");
        assertThat(payload.get("location").asText()).isEqualTo("Hytto");
        assertThat(payload.get("season").asText()).isEqualTo("Vinter");
    }

    @Test
    void createWithoutDateMeansUtenDato() {
        when(packingListService.createEmptyTrip(USER, "loc-spania", Season.SOMMER, null, null))
                .thenReturn(trip("new", "loc-spania", Season.SOMMER, null, null));

        CallToolResult result = tools.createPackingList(CONTEXT, request("location", "Spania", "season", "sommer"));

        assertThat(result.isError()).isFalse();
        verify(packingListService).createEmptyTrip(USER, "loc-spania", Season.SOMMER, null, null);
    }

    @Test
    void createRejectsBadDateUnknownSeasonAndMissingArgs() {
        assertThat(text(tools.createPackingList(CONTEXT, request("location", "Hytto", "season", "Vinter", "date", "14.02.2027"))))
                .contains("Invalid date");
        assertThat(text(tools.createPackingList(CONTEXT, request("location", "Hytto", "season", "Vinter", "date", "2027-02-30"))))
                .contains("Invalid date");
        assertThat(text(tools.createPackingList(CONTEXT, request("location", "Hytto", "season", "Jul"))))
                .contains("Unknown season");
        assertThat(text(tools.createPackingList(CONTEXT, request("location", "Hytto"))))
                .contains("required");
        verify(packingListService, never()).createEmptyTrip(anyString(), anyString(), any(), any(), any());
    }

    // ---- add_packing_items ----

    @Test
    void addPassesBatchAndReportsAddedAndSkipped() throws Exception {
        when(inventoryItemService.get(USER, "inv-1"))
                .thenReturn(new InventoryItemResponse("inv-1", "loc-hytto", "Sko", "Lavvo", null, null));
        PackingItem socks = new PackingItem("p1", "Ullsokker", false, 3, "tykke", null);
        PackingItem boots = new PackingItem("p2", "Lavvo", false, null, null, "inv-1");
        PackingTrip trip = trip("t1", "loc-hytto", Season.VINTER, null, null);
        trip.setCategories(new ArrayList<>(List.of(
                new PackingCategory("Undertøy", new ArrayList<>(List.of(socks))),
                new PackingCategory("Sko", new ArrayList<>(List.of(boots))))));
        when(packingListService.addItems(eq(USER), eq("t1"), anyList())).thenReturn(new AddItemsResult(
                trip, List.of(socks, boots), List.of(new NewItem("Undertøy", "Truser", null, null, null))));

        CallToolResult result = tools.addPackingItems(CONTEXT, request("list_id", "t1", "items", List.of(
                Map.of("category", "Undertøy", "name", "Ullsokker", "quantity", 3, "note", "tykke"),
                Map.of("category", "Sko", "name", "Lavvo", "item_id", "inv-1"),
                Map.of("category", "Undertøy", "name", "Truser"))));

        assertThat(result.isError()).isFalse();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(packingListService).addItems(eq(USER), eq("t1"), captor.capture());
        assertThat(captor.getValue()).containsExactly(
                new NewItem("Undertøy", "Ullsokker", 3, "tykke", null),
                new NewItem("Sko", "Lavvo", null, null, "inv-1"),
                new NewItem("Undertøy", "Truser", null, null, null));

        JsonNode payload = json(result);
        assertThat(payload.get("addedCount").asInt()).isEqualTo(2);
        assertThat(payload.at("/added/0/category").asText()).isEqualTo("Undertøy");
        assertThat(payload.at("/added/0/quantity").asInt()).isEqualTo(3);
        assertThat(payload.at("/added/1/item_id").asText()).isEqualTo("inv-1");
        assertThat(payload.get("skippedCount").asInt()).isEqualTo(1);
        assertThat(payload.at("/skipped/0").asText()).isEqualTo("Undertøy: Truser");
    }

    @Test
    void addRejectsItemIdThatIsNotTheUsers() {
        when(inventoryItemService.get(USER, "someone-elses"))
                .thenThrow(new ResponseStatusException(NOT_FOUND, "Item not found"));

        CallToolResult result = tools.addPackingItems(CONTEXT, request("list_id", "t1", "items", List.of(
                Map.of("category", "Sko", "name", "Lavvo", "item_id", "someone-elses"))));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("item_id");
        verify(packingListService, never()).addItems(anyString(), anyString(), anyList());
    }

    @Test
    void addValidatesItemsBeforeSavingAnything() {
        assertThat(text(tools.addPackingItems(CONTEXT, request("list_id", "t1", "items", List.of()))))
                .contains("non-empty");
        assertThat(text(tools.addPackingItems(CONTEXT, request("list_id", "t1", "items", List.of(
                Map.of("category", "Sko", "name", "Lavvo"), Map.of("name", "Uten kategori"))))))
                .contains("items[1]");
        assertThat(text(tools.addPackingItems(CONTEXT, request("list_id", "t1", "items", List.of(
                Map.of("category", "Sko", "name", "Lavvo", "quantity", 0))))))
                .contains("quantity");
        assertThat(text(tools.addPackingItems(CONTEXT, request("items", List.of(
                Map.of("category", "Sko", "name", "Lavvo"))))))
                .contains("list_id");
        verify(packingListService, never()).addItems(anyString(), anyString(), anyList());
    }

    @Test
    void unknownListBecomesToolError() {
        when(packingListService.addItems(eq(USER), eq("nope"), anyList()))
                .thenThrow(new ResponseStatusException(NOT_FOUND, "Packing list not found"));
        SyncToolSpecification add = specNamed(PackingMcpTools.ADD_PACKING_ITEMS);

        CallToolResult result = add.callHandler().apply(CONTEXT, request("list_id", "nope", "items", List.of(
                Map.of("category", "Sko", "name", "Lavvo"))));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("Packing list not found");
    }

    // ---- get_packing_list ----

    @Test
    void getReturnsCategoriesItemsAndCheckedState() throws Exception {
        PackingTrip trip = trip("t1", "loc-hytto", Season.VINTER, "2027-02-14", null);
        trip.setCategories(List.of(new PackingCategory("Tur", List.of(
                new PackingItem("p1", "Ullsokker", true, 2, null, null),
                new PackingItem("p2", "Hodelykt", false, null, null, null)))));
        when(packingListService.getTrip(USER, "t1")).thenReturn(trip);

        CallToolResult result = tools.getPackingList(CONTEXT, request("list_id", "t1"));

        JsonNode payload = json(result);
        assertThat(payload.get("location").asText()).isEqualTo("Hytto");
        assertThat(payload.get("date").asText()).isEqualTo("2027-02-14");
        assertThat(payload.get("itemCount").asInt()).isEqualTo(2);
        assertThat(payload.get("checkedCount").asInt()).isEqualTo(1);
        assertThat(payload.at("/categories/0/category").asText()).isEqualTo("Tur");
        assertThat(payload.at("/categories/0/items/0/id").asText()).isEqualTo("p1");
        assertThat(payload.at("/categories/0/items/0/checked").asBoolean()).isTrue();
        assertThat(payload.at("/categories/0/items/1/checked").asBoolean()).isFalse();
    }

    // ---- update_packing_item ----

    @Test
    void updateSendsOnlyGivenFieldsAndEmptyNoteClears() {
        when(packingListService.updateItem(USER, "p1", null, null, "", true))
                .thenReturn(new PackingItem("p1", "Ullsokker", true, null, null, null));

        CallToolResult result = tools.updatePackingItem(CONTEXT, request("id", "p1", "note", "", "checked", true));

        assertThat(result.isError()).isFalse();
        verify(packingListService).updateItem(USER, "p1", null, null, "", true);
    }

    @Test
    void updateRequiresSomethingToChange() {
        CallToolResult result = tools.updatePackingItem(CONTEXT, request("id", "p1"));

        assertThat(result.isError()).isTrue();
        verify(packingListService, never()).updateItem(anyString(), anyString(), any(), any(), any(), any());
    }

    @Test
    void updateRejectsNonBooleanChecked() {
        CallToolResult result = tools.updatePackingItem(CONTEXT, request("id", "p1", "checked", "ja"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("checked");
    }

    // ---- remove / reset / delete ----

    @Test
    void removeReportsIdsNotFound() throws Exception {
        when(packingListService.removeItems(USER, List.of("p1", "gone"))).thenReturn(List.of("gone"));

        CallToolResult result = tools.removePackingItems(CONTEXT, request("ids", List.of("p1", "gone")));

        JsonNode payload = json(result);
        assertThat(payload.get("removedCount").asInt()).isEqualTo(1);
        assertThat(payload.at("/notFound/0").asText()).isEqualTo("gone");
    }

    @Test
    void removeWithNoMatchesIsAnError() {
        when(packingListService.removeItems(USER, List.of("gone"))).thenReturn(List.of("gone"));

        assertThat(tools.removePackingItems(CONTEXT, request("ids", List.of("gone"))).isError()).isTrue();
    }

    @Test
    void resetOnlyClearsChecks() throws Exception {
        PackingTrip trip = trip("t1", "loc-hytto", Season.VINTER, null, null);
        trip.setCategories(List.of(new PackingCategory("Tur", List.of(
                new PackingItem("p1", "Ullsokker", false, null, null, null)))));
        when(packingListService.clearChecks(USER, "t1")).thenReturn(trip);

        CallToolResult result = tools.resetPackingList(CONTEXT, request("list_id", "t1"));

        assertThat(json(result).get("itemCount").asInt()).isEqualTo(1);
        verify(packingListService).clearChecks(USER, "t1");
        verify(packingListService, never()).resetTrip(anyString(), anyString());
    }

    @Test
    void deleteNamesTheDeletedList() throws Exception {
        when(packingListService.getTrip(USER, "t1")).thenReturn(trip("t1", "loc-hytto", Season.HOST, null, null));

        CallToolResult result = tools.deletePackingList(CONTEXT, request("list_id", "t1"));

        JsonNode payload = json(result);
        assertThat(payload.get("location").asText()).isEqualTo("Hytto");
        assertThat(payload.get("season").asText()).isEqualTo("Høst");
        verify(packingListService).deleteTrip(USER, "t1");
    }

    // ---- tool metadata ----

    @Test
    void descriptionsSayIdsAreInternalAndDeleteNeedsConfirmation() {
        assertThat(specNamed(PackingMcpTools.LIST_PACKING_LISTS).tool().description()).contains("never show");
        assertThat(specNamed(PackingMcpTools.CREATE_PACKING_LIST).tool().description()).contains("never show");
        assertThat(specNamed(PackingMcpTools.ADD_PACKING_ITEMS).tool().description())
                .contains("never show").contains("list_items");
        assertThat(specNamed(PackingMcpTools.GET_PACKING_LIST).tool().description()).contains("never show");
        assertThat(specNamed(PackingMcpTools.DELETE_PACKING_LIST).tool().description())
                .contains("confirm with the user");
    }

    @Test
    void annotationsMatchWhatEachToolDoes() {
        assertThat(specNamed(PackingMcpTools.LIST_PACKING_LISTS).tool().annotations().readOnlyHint()).isTrue();
        assertThat(specNamed(PackingMcpTools.GET_PACKING_LIST).tool().annotations().readOnlyHint()).isTrue();
        assertThat(specNamed(PackingMcpTools.DELETE_PACKING_LIST).tool().annotations().destructiveHint()).isTrue();
        assertThat(specNamed(PackingMcpTools.REMOVE_PACKING_ITEMS).tool().annotations().destructiveHint()).isTrue();
        assertThat(specNamed(PackingMcpTools.ADD_PACKING_ITEMS).tool().annotations().destructiveHint()).isFalse();
        assertThat(specNamed(PackingMcpTools.RESET_PACKING_LIST).tool().annotations().destructiveHint()).isFalse();
    }

    // ---- helpers ----

    private SyncToolSpecification specNamed(String name) {
        return tools.toolSpecifications().stream()
                .filter(spec -> spec.tool().name().equals(name))
                .findFirst().orElseThrow();
    }

    private static PackingTrip trip(String id, String locationId, Season season, String date, String note) {
        PackingTrip trip = new PackingTrip();
        trip.setId(id);
        trip.setUserId(USER);
        trip.setLocationId(locationId);
        trip.setSeason(season);
        trip.setTripDate(date);
        trip.setNote(note);
        return trip;
    }

    private static CallToolRequest request(Object... keyValues) {
        Map<String, Object> arguments = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            arguments.put((String) keyValues[i], keyValues[i + 1]);
        }
        return new CallToolRequest("test", arguments);
    }

    private JsonNode json(CallToolResult result) throws Exception {
        assertThat(result.isError()).as(text(result)).isFalse();
        return objectMapper.readTree(text(result));
    }

    private static String text(CallToolResult result) {
        return ((TextContent) result.content().get(0)).text();
    }
}
