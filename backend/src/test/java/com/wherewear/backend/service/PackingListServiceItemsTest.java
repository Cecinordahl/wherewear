package com.wherewear.backend.service;

import com.wherewear.backend.dto.CategoryTemplateDtos.CategoryTemplateResponse;
import com.wherewear.backend.dto.PackingListDtos.PackingCategoryDto;
import com.wherewear.backend.dto.PackingListDtos.PackingItemDto;
import com.wherewear.backend.dto.PackingListDtos.PackingTripResponse;
import com.wherewear.backend.dto.PackingListDtos.SavePackingTripRequest;
import com.wherewear.backend.model.Location;
import com.wherewear.backend.model.PackingCategory;
import com.wherewear.backend.model.PackingItem;
import com.wherewear.backend.model.PackingList;
import com.wherewear.backend.model.PackingTrip;
import com.wherewear.backend.model.Season;
import com.wherewear.backend.repository.InventoryItemRepository;
import com.wherewear.backend.repository.LocationRepository;
import com.wherewear.backend.repository.PackingListRepository;
import com.wherewear.backend.repository.PackingTripRepository;
import com.wherewear.backend.service.PackingListService.AddItemsResult;
import com.wherewear.backend.service.PackingListService.NewItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Item-level packing list operations against an in-memory trip store
 * (repositories mocked), so the actual list mutations are exercised.
 */
class PackingListServiceItemsTest {

    private static final String USER = "uid-1";

    private final PackingListRepository packingListRepository = mock(PackingListRepository.class);
    private final PackingTripRepository packingTripRepository = mock(PackingTripRepository.class);
    private final LocationRepository locationRepository = mock(LocationRepository.class);
    private final InventoryItemRepository inventoryItemRepository = mock(InventoryItemRepository.class);
    private final CategoryTemplateService categoryTemplateService = mock(CategoryTemplateService.class);
    private final PackingListService service = new PackingListService(
            packingListRepository, packingTripRepository, locationRepository, inventoryItemRepository,
            categoryTemplateService);

    private final Map<String, PackingTrip> store = new HashMap<>();

    @BeforeEach
    void setUp() {
        when(packingTripRepository.findById(any())).thenAnswer(inv -> store.get(inv.<String>getArgument(0)));
        when(packingTripRepository.findByUser(USER)).thenAnswer(inv -> new ArrayList<>(store.values()));
        when(packingTripRepository.save(any())).thenAnswer(inv -> {
            PackingTrip trip = inv.getArgument(0);
            if (trip.getId() == null) {
                trip.setId("generated-" + store.size());
            }
            store.put(trip.getId(), trip);
            return trip;
        });

        Location hytto = new Location();
        hytto.setId("loc-hytto");
        hytto.setUserId(USER);
        hytto.setName("Hytto");
        when(locationRepository.findById("loc-hytto")).thenReturn(hytto);
    }

    @Test
    void createEmptyTripHasNoCategoriesAndKeepsDateAndNote() {
        PackingTrip trip = service.createEmptyTrip(USER, "loc-hytto", Season.VINTER, "2027-02-14", "  Ta med ved ");

        assertThat(trip.getCategories()).isEmpty();
        assertThat(trip.getTripDate()).isEqualTo("2027-02-14");
        assertThat(trip.getNote()).isEqualTo("Ta med ved");
        assertThat(trip.getSeason()).isEqualTo(Season.VINTER);
        verify(categoryTemplateService, never()).listForLocationType(any(), any());
    }

    @Test
    void addItemsCreatesMissingCategoriesMatchesExistingOnesAndSkipsDuplicates() {
        PackingTrip trip = existingTrip(new PackingCategory("Undertøy",
                new ArrayList<>(List.of(new PackingItem("p0", "Ullsokker", true, null, null, null)))));

        AddItemsResult result = service.addItems(USER, trip.getId(), List.of(
                new NewItem("undertøy", "Truser", 5, null, null),        // existing category, other casing
                new NewItem("Undertøy", "ULLSOKKER", null, null, null),  // duplicate -> skipped
                new NewItem("Tur", "Hodelykt", null, "  med batterier ", "inv-9"),
                new NewItem("Tur", "Hodelykt", null, null, null)));      // duplicate within the batch -> skipped

        assertThat(result.added()).extracting(PackingItem::getName).containsExactly("Truser", "Hodelykt");
        assertThat(result.skipped()).extracting(NewItem::name).containsExactly("ULLSOKKER", "Hodelykt");

        PackingTrip saved = store.get(trip.getId());
        assertThat(saved.getCategories()).extracting(PackingCategory::getCategory).containsExactly("Undertøy", "Tur");
        assertThat(saved.getCategories().get(0).getItems()).extracting(PackingItem::getName)
                .containsExactly("Ullsokker", "Truser");
        PackingItem lamp = saved.getCategories().get(1).getItems().get(0);
        assertThat(lamp.getId()).isNotBlank();
        assertThat(lamp.isChecked()).isFalse();
        assertThat(lamp.getNote()).isEqualTo("med batterier");
        assertThat(lamp.getSourceInventoryItemId()).isEqualTo("inv-9");
        assertThat(saved.getCategories().get(0).getItems().get(1).getQuantity()).isEqualTo(5);
        verify(packingListRepository).save(any()); // folded into the default list, as web saves are
    }

    @Test
    void addItemsWithOnlyDuplicatesDoesNotSave() {
        PackingTrip trip = existingTrip(new PackingCategory("Tur",
                new ArrayList<>(List.of(new PackingItem("p0", "Hodelykt", false, null, null, null)))));
        int savesBefore = store.size();

        AddItemsResult result = service.addItems(USER, trip.getId(), List.of(new NewItem("Tur", "hodelykt", null, null, null)));

        assertThat(result.added()).isEmpty();
        assertThat(store).hasSize(savesBefore);
        verify(packingListRepository, never()).save(any());
    }

    @Test
    void getTripAssignsIdsToLegacyItemsOnce() {
        PackingItem legacy = new PackingItem(null, "Ullsokker", false, null, null, null);
        PackingTrip trip = existingTrip(new PackingCategory("Tur", new ArrayList<>(List.of(legacy))));

        String firstId = service.getTrip(USER, trip.getId()).getCategories().get(0).getItems().get(0).getId();
        String secondId = service.getTrip(USER, trip.getId()).getCategories().get(0).getItems().get(0).getId();

        assertThat(firstId).isNotBlank().isEqualTo(secondId);
    }

    @Test
    void updateItemChangesOnlyGivenFields() {
        PackingTrip trip = existingTrip(new PackingCategory("Tur", new ArrayList<>(List.of(
                new PackingItem("p1", "Ullsokker", false, 2, "tykke", null)))));

        service.updateItem(USER, "p1", null, null, null, true);
        PackingItem item = store.get(trip.getId()).getCategories().get(0).getItems().get(0);
        assertThat(item.isChecked()).isTrue();
        assertThat(item.getQuantity()).isEqualTo(2);
        assertThat(item.getNote()).isEqualTo("tykke");

        service.updateItem(USER, "p1", "Ullsokker (tynne)", 0, "", null);
        assertThat(item.getName()).isEqualTo("Ullsokker (tynne)");
        assertThat(item.getQuantity()).isNull();
        assertThat(item.getNote()).isNull();
        assertThat(item.isChecked()).isTrue();
    }

    @Test
    void updateUnknownItemIsNotFound() {
        existingTrip(new PackingCategory("Tur", new ArrayList<>()));

        assertThatThrownBy(() -> service.updateItem(USER, "missing", "x", null, null, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Packing item not found");
    }

    @Test
    void removeItemsRemovesByIdAndReportsUnknownIds() {
        PackingTrip trip = existingTrip(new PackingCategory("Tur", new ArrayList<>(List.of(
                new PackingItem("p1", "Ullsokker", false, null, null, null),
                new PackingItem("p2", "Hodelykt", false, null, null, null)))));

        List<String> notFound = service.removeItems(USER, List.of("p1", "nope"));

        assertThat(notFound).containsExactly("nope");
        assertThat(store.get(trip.getId()).getCategories().get(0).getItems())
                .extracting(PackingItem::getId).containsExactly("p2");
    }

    @Test
    void clearChecksKeepsItemsCategoriesDateAndNote() {
        PackingTrip trip = existingTrip(new PackingCategory("Tur", new ArrayList<>(List.of(
                new PackingItem("p1", "Ullsokker", true, null, null, null),
                new PackingItem("p2", "Hodelykt", true, null, null, null)))));
        trip.setTripDate("2027-02-14");
        trip.setNote("Ta med ved");

        service.clearChecks(USER, trip.getId());

        PackingTrip saved = store.get(trip.getId());
        assertThat(saved.getCategories().get(0).getItems()).hasSize(2).noneMatch(PackingItem::isChecked);
        assertThat(saved.getTripDate()).isEqualTo("2027-02-14");
        assertThat(saved.getNote()).isEqualTo("Ta med ved");
    }

    @Test
    void otherUsersTripIsForbidden() {
        PackingTrip trip = existingTrip(new PackingCategory("Tur", new ArrayList<>()));
        trip.setUserId("someone-else");

        assertThatThrownBy(() -> service.getTrip(USER, trip.getId()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Not your packing list");
    }

    @Test
    void webSaveKeepsIdQuantityNoteAndInventoryLink() {
        PackingTrip trip = existingTrip(new PackingCategory("Tur", new ArrayList<>()));

        PackingTripResponse response = service.saveTrip(USER, trip.getId(), new SavePackingTripRequest(null, null, List.of(
                new PackingCategoryDto("Tur", List.of(
                        new PackingItemDto("p1", "Ullsokker", true, 3, "tykke", "inv-1"),
                        new PackingItemDto(null, "Ny ting fra web", false, null, null, null))))));

        PackingItem kept = store.get(trip.getId()).getCategories().get(0).getItems().get(0);
        assertThat(kept.getId()).isEqualTo("p1");
        assertThat(kept.getQuantity()).isEqualTo(3);
        assertThat(kept.getNote()).isEqualTo("tykke");
        assertThat(kept.getSourceInventoryItemId()).isEqualTo("inv-1");
        assertThat(response.categories().get(0).items().get(1).id()).isNotBlank();
    }

    @Test
    void startedTripsAreDatedOrEditedAndSoonestFirst() {
        LocalDate today = LocalDate.now(PackingListService.ZONE);
        PackingTrip untouched = existingTrip(new PackingCategory("Tur", new ArrayList<>(List.of(
                new PackingItem("p1", "Ullsokker", true, null, null, "inv-1")))));
        untouched.setCreatedAt(new Date(1000));
        untouched.setUpdatedAt(new Date(1000));
        PackingTrip edited = existingTrip();
        edited.setCreatedAt(new Date(1000));
        edited.setUpdatedAt(new Date(2000));
        PackingTrip later = existingTrip();
        later.setTripDate(today.plusDays(10).toString());
        PackingTrip departingToday = existingTrip();
        departingToday.setTripDate(today.toString());
        PackingTrip past = existingTrip();
        past.setTripDate(today.minusDays(1).toString());

        assertThat(service.listStartedTrips(USER)).extracting(PackingTripResponse::id)
                .containsExactly(departingToday.getId(), later.getId(), edited.getId());
    }

    @Test
    void movedItemStaysInItsNewCategoryOnRegeneratedLists() {
        Map<String, PackingList> defaults = new HashMap<>();
        when(packingListRepository.findById(any())).thenAnswer(inv -> defaults.get(inv.<String>getArgument(0)));
        doAnswer(inv -> {
            PackingList list = inv.getArgument(0);
            return defaults.put(list.getId(), list);
        }).when(packingListRepository).save(any());
        when(categoryTemplateService.listForLocationType(any(), any())).thenReturn(List.of(
                new CategoryTemplateResponse("Klær", List.of("Genser", "Hodelykt")),
                new CategoryTemplateResponse("Tur", List.of("Kart"))));
        PackingTrip trip = existingTrip();
        PackingItemDto sweater = new PackingItemDto("p1", "Genser", false, null, null, null);
        PackingItemDto lamp = new PackingItemDto("p2", "Hodelykt", false, null, null, null);
        PackingItemDto map = new PackingItemDto("p3", "Kart", false, null, null, null);

        save(trip, List.of(sweater, lamp), List.of(map));
        save(trip, List.of(sweater), List.of(lamp, map));
        assertThat(itemNames(service.resetTrip(USER, trip.getId())))
                .containsExactly(List.of("Genser"), List.of("Kart", "Hodelykt"));

        // Another trip still holding it in the old category must not bring it back.
        save(existingTrip(), List.of(sweater, lamp), List.of(map));
        assertThat(itemNames(service.resetTrip(USER, trip.getId())))
                .containsExactly(List.of("Genser"), List.of("Kart", "Hodelykt"));

        // Moving it back undoes the move.
        save(trip, List.of(sweater), List.of(lamp, map));
        save(trip, List.of(sweater, lamp), List.of(map));
        assertThat(itemNames(service.resetTrip(USER, trip.getId())))
                .containsExactly(List.of("Genser", "Hodelykt"), List.of("Kart"));
    }

    private void save(PackingTrip trip, List<PackingItemDto> clothes, List<PackingItemDto> hiking) {
        service.saveTrip(USER, trip.getId(), new SavePackingTripRequest(null, null, List.of(
                new PackingCategoryDto("Klær", clothes), new PackingCategoryDto("Tur", hiking))));
    }

    private static List<List<String>> itemNames(PackingTripResponse trip) {
        return trip.categories().stream().map(c -> c.items().stream().map(PackingItemDto::name).toList()).toList();
    }

    private PackingTrip existingTrip(PackingCategory... categories) {
        PackingTrip trip = new PackingTrip();
        trip.setId("t-" + store.size());
        trip.setUserId(USER);
        trip.setLocationId("loc-hytto");
        trip.setSeason(Season.VINTER);
        trip.setCategories(new ArrayList<>(List.of(categories)));
        store.put(trip.getId(), trip);
        return trip;
    }
}
