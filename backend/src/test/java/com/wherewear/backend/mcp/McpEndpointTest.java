package com.wherewear.backend.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.model.InventoryItem;
import com.wherewear.backend.model.LocationType;
import com.wherewear.backend.security.McpAuthFilter;
import com.wherewear.backend.semanticsearch.SemanticSearchService;
import com.wherewear.backend.service.PackingListService;
import com.wherewear.backend.service.CategoryService;
import com.wherewear.backend.service.InventoryItemService;
import com.wherewear.backend.service.LocationService;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

/**
 * Drives the real MCP stack (auth filter -> stateless transport -> server ->
 * tools) with JSON-RPC over mock HTTP, services mocked. Proves the user id
 * survives the hop onto the SDK's scheduler threads.
 */
class McpEndpointTest {

    private static final String VALID_KEY = "valid-key";
    private static final String USER = "uid-1";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final LocationService locationService = mock(LocationService.class);
    private final InventoryItemService inventoryItemService = mock(InventoryItemService.class);
    private final CategoryService categoryService = mock(CategoryService.class);
    private final SemanticSearchService semanticSearchService = mock(SemanticSearchService.class);
    private final PackingListService packingListService = mock(PackingListService.class);

    private HttpServletStatelessServerTransport transport;
    private McpStatelessSyncServer server;
    private McpAuthFilter authFilter;

    @BeforeEach
    void setUp() {
        McpServerConfig config = new McpServerConfig();
        transport = config.mcpTransport();
        McpToolSupport support = new McpToolSupport(objectMapper);
        server = config.mcpServer(transport,
                new WardrobeMcpTools(locationService, inventoryItemService, categoryService, semanticSearchService, support),
                new WardrobeEditMcpTools(locationService, inventoryItemService, categoryService, support),
                new PackingMcpTools(locationService, inventoryItemService, packingListService, support),
                new ItemGridApp(locationService, inventoryItemService, support));
        authFilter = new McpAuthFilter(request ->
                ("Bearer " + VALID_KEY).equals(request.getHeader("Authorization")) ? Optional.of(USER) : Optional.empty());

        when(locationService.listForUser(USER)).thenReturn(List.of(
                new LocationResponse("loc-bergen", "Bergen", LocationType.CABIN, "🏔️"),
                new LocationResponse("loc-spania", "Spania", LocationType.FLIGHT, null)));
        when(inventoryItemService.listForLocation(USER, "loc-bergen")).thenReturn(List.of(
                new InventoryItemResponse("i1", "loc-bergen", "Sko", "Joggesko", "Nike", "data:image/jpeg;base64,AAAA"),
                new InventoryItemResponse("i2", "loc-bergen", "Ytterklær", "Regnjakke", null, null),
                new InventoryItemResponse("i3", "loc-bergen", "Sko", "Gummistøvler", null, null)));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void rejectsCallWithoutKey() throws Exception {
        MockHttpServletResponse response = post(rpc(1, "tools/list", "{}"), null);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(locationService, never()).listForUser(any());
    }

    @Test
    void initializeAndListTools() throws Exception {
        JsonNode init = result(post(rpc(1, "initialize", """
                {"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}"""),
                VALID_KEY));
        assertThat(init.at("/result/serverInfo/name").asText()).isEqualTo("wherewear");

        JsonNode tools = result(post(rpc(2, "tools/list", "{}"), VALID_KEY));
        List<String> toolNames = new ArrayList<>();
        tools.at("/result/tools").forEach(tool -> toolNames.add(tool.get("name").asText()));
        assertThat(toolNames)
                .containsExactlyInAnyOrder("list_locations", "list_items", "get_item_photos", "search_items",
                        "show_items", "get_item_thumbnails",
                        "add_item", "update_item", "move_item", "delete_item",
                        "list_packing_lists", "create_packing_list", "add_packing_items", "get_packing_list",
                        "update_packing_item", "remove_packing_items", "reset_packing_list", "delete_packing_list");
    }

    @Test
    void listItemsReturnsGroupedItemsWithoutPhotos() throws Exception {
        JsonNode response = result(post(rpc(3, "tools/call", """
                {"name":"list_items","arguments":{"location":"bergen"}}"""), VALID_KEY));

        assertThat(response.at("/result/isError").asBoolean()).isFalse();
        String text = response.at("/result/content/0/text").asText();
        JsonNode payload = objectMapper.readTree(text);
        assertThat(payload.get("location").asText()).isEqualTo("Bergen");
        assertThat(payload.get("itemCount").asInt()).isEqualTo(3);
        assertThat(payload.at("/itemsByCategory/Sko").findValuesAsText("name"))
                .containsExactly("Joggesko", "Gummistøvler");
        assertThat(text).doesNotContain("base64").doesNotContain("photo");
        assertThat(payload.at("/itemsByCategory/Sko/0/id").asText()).isEqualTo("i1");
    }

    @Test
    void advertisesMcpAppsExtensionAndUiMetadata() throws Exception {
        JsonNode init = result(post(rpc(20, "initialize", """
                {"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}"""),
                VALID_KEY));
        assertThat(init.at("/result/capabilities/extensions/io.modelcontextprotocol~1ui/mimeTypes/0").asText())
                .isEqualTo("text/html;profile=mcp-app");

        JsonNode tools = result(post(rpc(21, "tools/list", "{}"), VALID_KEY)).at("/result/tools");
        JsonNode showItems = toolNamed(tools, "show_items");
        JsonNode thumbnails = toolNamed(tools, "get_item_thumbnails");
        assertThat(showItems.at("/_meta/ui/resourceUri").asText()).isEqualTo("ui://wherewear/item-grid.html");
        assertThat(showItems.at("/_meta/ui/visibility").isMissingNode()).isTrue();
        assertThat(showItems.at("/_meta/ui~1resourceUri").asText()).isEqualTo("ui://wherewear/item-grid.html");
        assertThat(thumbnails.at("/_meta/ui/visibility/0").asText()).isEqualTo("app");
        assertThat(thumbnails.at("/_meta/ui/visibility").size()).isEqualTo(1);
    }

    @Test
    void servesGridHtmlAsMcpAppResource() throws Exception {
        JsonNode read = result(post(rpc(22, "resources/read", """
                {"uri":"ui://wherewear/item-grid.html"}"""), VALID_KEY));

        JsonNode contents = read.at("/result/contents/0");
        assertThat(contents.get("mimeType").asText()).isEqualTo("text/html;profile=mcp-app");
        assertThat(contents.get("text").asText()).startsWith("<!DOCTYPE html>").contains("ui/initialize");
        assertThat(contents.at("/_meta/ui/prefersBorder").asBoolean()).isTrue();
    }

    @Test
    void showItemsReturnsStructuredItemsWithoutPhotoData() throws Exception {
        JsonNode response = result(post(rpc(23, "tools/call", """
                {"name":"show_items","arguments":{"location":"bergen"}}"""), VALID_KEY));

        assertThat(response.at("/result/content/0/text").asText()).contains("3 items at Bergen (1 with photos)");
        JsonNode items = response.at("/result/structuredContent/items");
        assertThat(items.size()).isEqualTo(3);
        assertThat(response.at("/result/structuredContent/location").asText()).isEqualTo("Bergen");
        assertThat(response.toString()).doesNotContain("base64");
    }

    @Test
    void thumbnailsToolReturnsDataUrlsForOwnedItemsWithPhotos() throws Exception {
        when(inventoryItemService.get(USER, "i1")).thenReturn(
                new InventoryItemResponse("i1", "loc-bergen", "Sko", "Joggesko", "Nike", "data:image/jpeg;base64,AAAA"));
        when(inventoryItemService.get(USER, "i2")).thenReturn(
                new InventoryItemResponse("i2", "loc-bergen", "Ytterklær", "Regnjakke", null, null));
        when(inventoryItemService.get(USER, "nope")).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));

        JsonNode response = result(post(rpc(24, "tools/call", """
                {"name":"get_item_thumbnails","arguments":{"item_ids":["i1","i2","nope"]}}"""), VALID_KEY));

        JsonNode photos = response.at("/result/structuredContent/photos");
        assertThat(photos.size()).isEqualTo(1);
        assertThat(photos.get("i1").asText()).isEqualTo("data:image/jpeg;base64,AAAA");
    }

    @Test
    void searchItemsPassesLocationFilterAndRoundsScores() throws Exception {
        InventoryItem sweater = new InventoryItem();
        sweater.setId("i9");
        sweater.setName("Strikkegenser");
        sweater.setBrand("Selected");
        sweater.setCategory("Hverdagsklær");
        sweater.setPhotoDataUrl("data:image/jpeg;base64,AAAA");
        when(semanticSearchService.search(USER, "noe varmt", "loc-bergen", 5)).thenReturn(List.of(
                new SemanticSearchService.SemanticHit(sweater, "Bergen", 0.812345)));

        JsonNode response = result(post(rpc(30, "tools/call", """
                {"name":"search_items","arguments":{"query":"noe varmt","location":"bergen","limit":5}}"""), VALID_KEY));

        JsonNode payload = objectMapper.readTree(response.at("/result/content/0/text").asText());
        assertThat(payload.at("/hits/0/name").asText()).isEqualTo("Strikkegenser");
        assertThat(payload.at("/hits/0/location").asText()).isEqualTo("Bergen");
        assertThat(payload.at("/hits/0/score").asDouble()).isEqualTo(0.812);
        assertThat(payload.at("/hits/0/hasPhoto").asBoolean()).isTrue();
        assertThat(response.toString()).doesNotContain("base64");
    }

    @Test
    void searchItemsReportsMissingGeminiKeyAsToolError() throws Exception {
        when(semanticSearchService.search(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenThrow(
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI features aren't configured yet"));

        JsonNode response = result(post(rpc(31, "tools/call", """
                {"name":"search_items","arguments":{"query":"regntøy"}}"""), VALID_KEY));

        assertThat(response.at("/result/isError").asBoolean()).isTrue();
        assertThat(response.at("/result/content/0/text").asText()).contains("aren't configured");
    }

    private static JsonNode toolNamed(JsonNode tools, String name) {
        for (JsonNode tool : tools) {
            if (tool.get("name").asText().equals(name)) {
                return tool;
            }
        }
        throw new AssertionError("No tool " + name);
    }

    @Test
    void listItemsFlagsWhichItemsHavePhotos() throws Exception {
        JsonNode response = result(post(rpc(7, "tools/call", """
                {"name":"list_items","arguments":{"location":"Bergen"}}"""), VALID_KEY));

        JsonNode payload = objectMapper.readTree(response.at("/result/content/0/text").asText());
        assertThat(payload.at("/itemsByCategory/Sko/0/hasPhoto").asBoolean()).isTrue();
        assertThat(payload.at("/itemsByCategory/Sko/1/hasPhoto").asBoolean()).isFalse();
    }

    @Test
    void getItemPhotosReturnsImagesLabelledPerItem() throws Exception {
        when(inventoryItemService.get(USER, "i1")).thenReturn(
                new InventoryItemResponse("i1", "loc-bergen", "Sko", "Joggesko", "Nike", "data:image/jpeg;base64,AAAA"));
        when(inventoryItemService.get(USER, "i2")).thenReturn(
                new InventoryItemResponse("i2", "loc-bergen", "Ytterklær", "Regnjakke", null, null));
        when(inventoryItemService.get(USER, "nope")).thenThrow(
                new ResponseStatusException(HttpStatus.NOT_FOUND));

        JsonNode response = result(post(rpc(8, "tools/call", """
                {"name":"get_item_photos","arguments":{"item_ids":["i1","i2","nope"]}}"""), VALID_KEY));

        JsonNode content = response.at("/result/content");
        assertThat(response.at("/result/isError").asBoolean()).isFalse();
        assertThat(content.get(0).get("text").asText()).isEqualTo("Joggesko (Nike) - Sko:");
        assertThat(content.get(1).get("type").asText()).isEqualTo("image");
        assertThat(content.get(1).get("mimeType").asText()).isEqualTo("image/jpeg");
        assertThat(content.get(1).get("data").asText()).isEqualTo("AAAA");
        assertThat(content.get(2).get("text").asText()).isEqualTo("Regnjakke - Ytterklær: no photo.");
        assertThat(content.get(3).get("text").asText()).isEqualTo("Item nope: not found.");
    }

    @Test
    void getItemPhotosRejectsTooManyIds() throws Exception {
        JsonNode response = result(post(rpc(9, "tools/call", """
                {"name":"get_item_photos","arguments":{"item_ids":["a","b","c","d","e","f","g"]}}"""), VALID_KEY));

        assertThat(response.at("/result/isError").asBoolean()).isTrue();
    }

    @Test
    void listItemsFiltersByCategory() throws Exception {
        JsonNode response = result(post(rpc(4, "tools/call", """
                {"name":"list_items","arguments":{"location":"Bergen","category":"ytterklær"}}"""), VALID_KEY));

        JsonNode payload = objectMapper.readTree(response.at("/result/content/0/text").asText());
        assertThat(payload.get("itemCount").asInt()).isEqualTo(1);
        assertThat(payload.at("/itemsByCategory/Ytterklær/0/name").asText()).isEqualTo("Regnjakke");
    }

    @Test
    void unknownLocationIsToolErrorListingKnownLocations() throws Exception {
        JsonNode response = result(post(rpc(5, "tools/call", """
                {"name":"list_items","arguments":{"location":"Oslo"}}"""), VALID_KEY));

        assertThat(response.at("/result/isError").asBoolean()).isTrue();
        assertThat(response.at("/result/content/0/text").asText()).contains("Bergen, Spania");
    }

    @Test
    void listLocations() throws Exception {
        JsonNode response = result(post(rpc(6, "tools/call", """
                {"name":"list_locations","arguments":{}}"""), VALID_KEY));

        JsonNode payload = objectMapper.readTree(response.at("/result/content/0/text").asText());
        assertThat(payload.findValuesAsText("name")).containsExactly("Bergen", "Spania");
    }

    private static String rpc(int id, String method, String params) {
        return """
                {"jsonrpc":"2.0","id":%d,"method":"%s","params":%s}""".formatted(id, method, params);
    }

    private MockHttpServletResponse post(String body, String key) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", McpUserContext.ENDPOINT);
        request.setContentType("application/json");
        request.addHeader("Accept", "application/json, text/event-stream");
        if (key != null) {
            request.addHeader("Authorization", "Bearer " + key);
        }
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        new MockFilterChain(transport, authFilter).doFilter(request, response);
        return response;
    }

    private JsonNode result(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode json = objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(json.has("error")).as("JSON-RPC error: %s", json).isFalse();
        return json;
    }
}
