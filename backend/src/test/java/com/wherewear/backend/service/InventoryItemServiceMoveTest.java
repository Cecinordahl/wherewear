package com.wherewear.backend.service;

import com.wherewear.backend.model.InventoryItem;
import com.wherewear.backend.model.Location;
import com.wherewear.backend.productlookup.ProductLookupService;
import com.wherewear.backend.repository.InventoryItemRepository;
import com.wherewear.backend.repository.LocationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryItemServiceMoveTest {

    private final InventoryItemRepository itemRepository = mock(InventoryItemRepository.class);
    private final LocationRepository locationRepository = mock(LocationRepository.class);
    private final InventoryItemService service =
            new InventoryItemService(itemRepository, locationRepository, mock(ProductLookupService.class));

    private InventoryItem item;

    @BeforeEach
    void setUp() {
        item = new InventoryItem();
        item.setId("i1");
        item.setUserId("uid-1");
        item.setLocationId("loc-a");
        item.setCategory("Yttertøy");
        item.setName("Fleece");
        when(itemRepository.findById("i1")).thenReturn(item);
        when(itemRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void movesToOwnLocationWithNewCategory() {
        when(locationRepository.findById("loc-b")).thenReturn(location("loc-b", "uid-1"));

        var moved = service.move("uid-1", "i1", "loc-b", "Tur");

        assertThat(moved.locationId()).isEqualTo("loc-b");
        assertThat(moved.category()).isEqualTo("Tur");
    }

    @Test
    void refusesToMoveIntoSomeoneElsesLocation() {
        when(locationRepository.findById("loc-x")).thenReturn(location("loc-x", "uid-2"));

        assertThatThrownBy(() -> service.move("uid-1", "i1", "loc-x", "Tur"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Not your location");
        verify(itemRepository, never()).save(any());
    }

    @Test
    void refusesToMoveSomeoneElsesItem() {
        item.setUserId("uid-2");

        assertThatThrownBy(() -> service.move("uid-1", "i1", "loc-b", "Tur"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Not your item");
    }

    private static Location location(String id, String userId) {
        Location location = new Location();
        location.setId(id);
        location.setUserId(userId);
        return location;
    }
}
