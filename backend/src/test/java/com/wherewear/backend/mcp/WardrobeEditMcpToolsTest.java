package com.wherewear.backend.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemRequest;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemResponse;
import com.wherewear.backend.dto.InventoryItemDtos.InventoryItemUpdateRequest;
import com.wherewear.backend.dto.LocationDtos.LocationResponse;
import com.wherewear.backend.model.LocationType;
import com.wherewear.backend.service.CategoryService;
import com.wherewear.backend.service.InventoryItemService;
import com.wherewear.backend.service.LocationService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpStatus.NOT_FOUND;

class WardrobeEditMcpToolsTest {

    private static final String USER = "uid-1";
    private static final McpTransportContext CONTEXT =
            McpTransportContext.create(Map.of(McpUserContext.USER_ID_ATTRIBUTE, USER));

    private static final LocationResponse BERGEN = new LocationResponse("loc-bergen", "Bergen", LocationType.FLIGHT, null);
    private static final LocationResponse HYTTO = new LocationResponse("loc-hytto", "Hytto", LocationType.CABIN, null);

    private final LocationService locationService = mock(LocationService.class);
    private final InventoryItemService inventoryItemService = mock(InventoryItemService.class);
    private final CategoryService categoryService = mock(CategoryService.class);
    private final WardrobeEditMcpTools tools = new WardrobeEditMcpTools(
            locationService, inventoryItemService, categoryService, new McpToolSupport(new ObjectMapper()));

    private final InventoryItemResponse jacket =
            new InventoryItemResponse("i1", "loc-bergen", "Hverdagsklær", "Jakke", "Zara", null);

    @BeforeEach
    void setUp() {
        when(locationService.listForUser(USER)).thenReturn(List.of(BERGEN, HYTTO));
        when(categoryService.listForLocationType(USER, LocationType.FLIGHT))
                .thenReturn(List.of("Toalettsaker", "Hverdagsklær", "Yttertøy"));
        when(categoryService.listForLocationType(USER, LocationType.CABIN))
                .thenReturn(List.of("Tur", "Hverdagsklær"));
        when(inventoryItemService.get(USER, "i1")).thenReturn(jacket);
    }

    @Test
    void addItemUsesCanonicalCategoryAndLocationId() {
        when(inventoryItemService.create(any(), any())).thenReturn(
                new InventoryItemResponse("new", "loc-bergen", "Yttertøy", "Regnjakke", null, null));

        CallToolResult result = tools.addItem(CONTEXT, request(
                "location", "bergen", "category", "yttertøy", "name", "Regnjakke"));

        assertThat(result.isError()).isFalse();
        verify(inventoryItemService).create(USER,
                new InventoryItemRequest("loc-bergen", "Yttertøy", "Regnjakke", null, null));
    }

    @Test
    void addItemRejectsUnknownCategoryInsteadOfInventingOne() {
        CallToolResult result = tools.addItem(CONTEXT, request(
                "location", "Bergen", "category", "Regntøy", "name", "Regnjakke"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Toalettsaker, Hverdagsklær, Yttertøy");
        verify(inventoryItemService, never()).create(any(), any());
    }

    @Test
    void addItemRejectsUnknownLocation() {
        CallToolResult result = tools.addItem(CONTEXT, request(
                "location", "Oslo", "category", "Yttertøy", "name", "Regnjakke"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Bergen, Hytto");
    }

    @Test
    void updateItemChangesOnlySentFieldsAndEmptyBrandClears() {
        when(inventoryItemService.update(any(), any(), any())).thenReturn(jacket);

        tools.updateItem(CONTEXT, request("item_id", "i1", "brand", ""));

        verify(inventoryItemService).update(USER, "i1", new InventoryItemUpdateRequest("Hverdagsklær", "Jakke", null));
    }

    @Test
    void updateItemKeepsBrandWhenAbsent() {
        when(inventoryItemService.update(any(), any(), any())).thenReturn(jacket);

        tools.updateItem(CONTEXT, request("item_id", "i1", "name", "Dressjakke"));

        verify(inventoryItemService).update(USER, "i1", new InventoryItemUpdateRequest("Hverdagsklær", "Dressjakke", "Zara"));
    }

    @Test
    void moveItemRequiresCategoryThatExistsAtTarget() {
        InventoryItemResponse fleece = new InventoryItemResponse("i2", "loc-bergen", "Yttertøy", "Fleece", null, null);
        when(inventoryItemService.get(USER, "i2")).thenReturn(fleece);

        CallToolResult result = tools.moveItem(CONTEXT, request("item_id", "i2", "to_location", "Hytto"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Hytto").contains("Tur, Hverdagsklær");
        verify(inventoryItemService, never()).move(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void moveItemWithValidTargetCategory() {
        InventoryItemResponse fleece = new InventoryItemResponse("i2", "loc-bergen", "Yttertøy", "Fleece", null, null);
        when(inventoryItemService.get(USER, "i2")).thenReturn(fleece);
        when(inventoryItemService.move(USER, "i2", "loc-hytto", "Tur"))
                .thenReturn(new InventoryItemResponse("i2", "loc-hytto", "Tur", "Fleece", null, null));

        CallToolResult result = tools.moveItem(CONTEXT, request("item_id", "i2", "to_location", "hytto", "category", "tur"));

        assertThat(result.isError()).isFalse();
        assertThat(text(result)).contains("\"location\":\"Hytto\"");
    }

    @Test
    void moveItemToSameLocationIsError() {
        CallToolResult result = tools.moveItem(CONTEXT, request("item_id", "i1", "to_location", "Bergen"));

        assertThat(result.isError()).isTrue();
    }

    @Test
    void deleteItemReportsWhatWasDeleted() {
        CallToolResult result = tools.deleteItem(CONTEXT, request("item_id", "i1"));

        assertThat(result.isError()).isFalse();
        assertThat(text(result)).contains("deleted").contains("Jakke").contains("Bergen");
        verify(inventoryItemService).delete(USER, "i1");
    }

    @Test
    void serviceErrorsBecomeToolErrors() {
        when(inventoryItemService.get(USER, "nope")).thenThrow(new ResponseStatusException(NOT_FOUND, "Item not found"));
        SyncToolSpecification delete = tools.toolSpecifications().stream()
                .filter(spec -> spec.tool().name().equals(WardrobeEditMcpTools.DELETE_ITEM))
                .findFirst().orElseThrow();

        CallToolResult result = delete.callHandler().apply(CONTEXT, request("item_id", "nope"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("Item not found");
    }

    @Test
    void deleteIsMarkedDestructive() {
        assertThat(tools.toolSpecifications()).allSatisfy(spec -> {
            boolean isDelete = spec.tool().name().equals(WardrobeEditMcpTools.DELETE_ITEM);
            assertThat(spec.tool().annotations().destructiveHint()).isEqualTo(isDelete);
            assertThat(spec.tool().annotations().readOnlyHint()).isFalse();
        });
    }

    private static CallToolRequest request(String... keyValues) {
        Map<String, Object> arguments = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            arguments.put(keyValues[i], keyValues[i + 1]);
        }
        return new CallToolRequest("test", arguments);
    }

    private static String text(CallToolResult result) {
        return ((TextContent) result.content().get(0)).text();
    }
}
