package com.wherewear.backend.service;

import com.wherewear.backend.dto.PackingListDtos.PackingCategoryDto;
import com.wherewear.backend.dto.PackingListDtos.PackingItemDto;
import com.wherewear.backend.dto.PackingListDtos.PackingTripResponse;
import com.wherewear.backend.dto.PackingListDtos.PackingTripsResponse;
import com.wherewear.backend.dto.PackingListDtos.SavePackingTripRequest;
import com.wherewear.backend.model.*;
import com.wherewear.backend.repository.InventoryItemRepository;
import com.wherewear.backend.repository.LocationRepository;
import com.wherewear.backend.repository.PackingListRepository;
import com.wherewear.backend.repository.PackingTripRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
public class PackingListService {

    // The app's users are in Norway; a trip turns historic the day after its date there.
    public static final ZoneId ZONE = ZoneId.of("Europe/Oslo");

    private static final Comparator<PackingTrip> SOONEST_FIRST = Comparator
            .comparing(PackingTrip::getTripDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(PackingTrip::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()));

    private final PackingListRepository packingListRepository;
    private final PackingTripRepository packingTripRepository;
    private final LocationRepository locationRepository;
    private final InventoryItemRepository inventoryItemRepository;
    private final CategoryTemplateService categoryTemplateService;

    public PackingListService(
            PackingListRepository packingListRepository,
            PackingTripRepository packingTripRepository,
            LocationRepository locationRepository,
            InventoryItemRepository inventoryItemRepository,
            CategoryTemplateService categoryTemplateService
    ) {
        this.packingListRepository = packingListRepository;
        this.packingTripRepository = packingTripRepository;
        this.locationRepository = locationRepository;
        this.inventoryItemRepository = inventoryItemRepository;
        this.categoryTemplateService = categoryTemplateService;
    }

    /**
     * Lists the trips for a location+season. If none are upcoming (e.g. the
     * last trip's date just passed), a fresh one is created from the default
     * list so there's always a list to work on.
     */
    public PackingTripsResponse listTrips(String userId, String locationId, Season season) {
        Location location = requireOwnedLocation(userId, locationId);
        LocalDate today = LocalDate.now(ZONE);
        List<PackingTrip> trips = packingTripRepository.findByLocationAndSeason(userId, location.getId(), season);
        trips.forEach(this::ensureItemIds);

        List<PackingTrip> active = new ArrayList<>(trips.stream().filter(t -> !isPast(t, today)).toList());
        List<PackingTrip> past = new ArrayList<>(trips.stream().filter(t -> isPast(t, today)).toList());

        if (active.isEmpty()) {
            active.add(trips.isEmpty() ? createFirstTrip(userId, location, season) : newTrip(userId, location, season, null));
        }
        active.sort(SOONEST_FIRST);
        past.sort(SOONEST_FIRST.reversed());

        return new PackingTripsResponse(
                active.stream().map(t -> toResponse(t, today)).toList(),
                past.stream().map(t -> toResponse(t, today)).toList()
        );
    }

    /**
     * The user's current trips across all locations and seasons, soonest first.
     * Read-only. Leaves out untouched, undated lists, since listTrips creates
     * those automatically just from opening a season.
     */
    public List<PackingTripResponse> listStartedTrips(String userId) {
        LocalDate today = LocalDate.now(ZONE);
        return packingTripRepository.findByUser(userId).stream()
                .filter(t -> !isPast(t, today) && isStarted(t))
                .sorted(SOONEST_FIRST)
                .map(t -> toResponse(t, today))
                .toList();
    }

    public PackingTripResponse createTrip(String userId, String locationId, Season season, String tripDate) {
        Location location = requireOwnedLocation(userId, locationId);
        return toResponse(newTrip(userId, location, season, tripDate), LocalDate.now(ZONE));
    }

    /** Saves the trip and folds any new categories/items into the default list. */
    public PackingTripResponse saveTrip(String userId, String tripId, SavePackingTripRequest request) {
        PackingTrip trip = requireOwnedTrip(userId, tripId);
        trip.setTripDate(request.tripDate());
        trip.setNote(request.note() == null || request.note().isBlank() ? null : request.note().trim());
        List<PackingCategory> categories = request.categories().stream()
                .map(PackingListService::fromDto)
                .toList();
        List<Move> moves = findMoves(trip.getCategories(), categories);
        trip.setCategories(categories);
        trip.setUpdatedAt(null);
        packingTripRepository.save(trip);
        mergeIntoDefault(userId, trip.getLocationId(), trip.getSeason(), trip.getCategories(), moves);
        return toResponse(trip, LocalDate.now(ZONE));
    }

    /** Re-generates the trip from templates + default list + inventory, discarding edits but keeping the date. */
    public PackingTripResponse resetTrip(String userId, String tripId) {
        PackingTrip trip = requireOwnedTrip(userId, tripId);
        Location location = requireOwnedLocation(userId, trip.getLocationId());
        trip.setCategories(generateCategories(userId, location, trip.getSeason()));
        trip.setUpdatedAt(null);
        packingTripRepository.save(trip);
        return toResponse(trip, LocalDate.now(ZONE));
    }

    public void deleteTrip(String userId, String tripId) {
        requireOwnedTrip(userId, tripId);
        packingTripRepository.deleteById(tripId);
    }

    // ---- Item-level operations (used by the MCP tools) ----

    /** All of the user's trips, optionally filtered. Read-only: unlike listTrips, never creates a trip. */
    public List<PackingTrip> findTrips(String userId, String locationId, Season season) {
        LocalDate today = LocalDate.now(ZONE);
        return packingTripRepository.findByUser(userId).stream()
                .filter(t -> locationId == null || locationId.equals(t.getLocationId()))
                .filter(t -> season == null || season == t.getSeason())
                .sorted(Comparator.comparing((PackingTrip t) -> isPast(t, today)).thenComparing(SOONEST_FIRST))
                .toList();
    }

    /** Creates an empty trip (no template/inventory prefill) - the caller fills it with addItems. */
    public PackingTrip createEmptyTrip(String userId, String locationId, Season season, String tripDate, String note) {
        Location location = requireOwnedLocation(userId, locationId);
        PackingTrip trip = new PackingTrip();
        trip.setUserId(userId);
        trip.setLocationId(location.getId());
        trip.setSeason(season);
        trip.setTripDate(tripDate);
        trip.setNote(note == null || note.isBlank() ? null : note.trim());
        return packingTripRepository.save(trip);
    }

    /** The trip with every item carrying a stable id (assigned and saved on first read if missing). */
    public PackingTrip getTrip(String userId, String tripId) {
        PackingTrip trip = requireOwnedTrip(userId, tripId);
        ensureItemIds(trip);
        return trip;
    }

    public record NewItem(String category, String name, Integer quantity, String note, String inventoryItemId) {
    }

    public record AddItemsResult(PackingTrip trip, List<PackingItem> added, List<NewItem> skipped) {
    }

    /**
     * Adds items in one save. Categories are matched case-insensitively and
     * created when missing; an item whose name already exists in its category
     * is skipped (reported back) rather than duplicated.
     */
    public AddItemsResult addItems(String userId, String tripId, List<NewItem> newItems) {
        PackingTrip trip = getTrip(userId, tripId);
        List<PackingCategory> categories = mutableCopy(trip.getCategories());
        List<PackingItem> added = new ArrayList<>();
        List<NewItem> skipped = new ArrayList<>();
        for (NewItem newItem : newItems) {
            PackingCategory category = categories.stream()
                    .filter(c -> c.getCategory().trim().equalsIgnoreCase(newItem.category().trim()))
                    .findFirst()
                    .orElse(null);
            if (category == null) {
                category = new PackingCategory(newItem.category().trim(), new ArrayList<>());
                categories.add(category);
            }
            List<String> existing = category.getItems().stream().map(PackingItem::getName).toList();
            if (containsName(existing, newItem.name())) {
                skipped.add(newItem);
                continue;
            }
            PackingItem item = new PackingItem(PackingItem.newId(), newItem.name().trim(), false,
                    newItem.quantity(), blankToNull(newItem.note()), newItem.inventoryItemId());
            category.getItems().add(item);
            added.add(item);
        }
        if (!added.isEmpty()) {
            trip.setCategories(categories);
            trip.setUpdatedAt(null);
            packingTripRepository.save(trip);
            mergeIntoDefault(userId, trip.getLocationId(), trip.getSeason(), trip.getCategories());
        }
        return new AddItemsResult(trip, added, skipped);
    }

    /**
     * Changes one item, found by its id among the user's trips. Null arguments
     * mean "keep"; an empty note clears it, and quantity 0 clears the quantity.
     */
    public PackingItem updateItem(String userId, String itemId, String name, Integer quantity, String note, Boolean checked) {
        PackingTrip trip = requireTripContainingItem(userId, itemId);
        PackingItem item = findItem(trip, itemId).orElseThrow();
        if (name != null && !name.isBlank()) {
            item.setName(name.trim());
        }
        if (quantity != null) {
            item.setQuantity(quantity <= 0 ? null : quantity);
        }
        if (note != null) {
            item.setNote(blankToNull(note));
        }
        if (checked != null) {
            item.setChecked(checked);
        }
        trip.setUpdatedAt(null);
        packingTripRepository.save(trip);
        if (name != null) {
            mergeIntoDefault(userId, trip.getLocationId(), trip.getSeason(), trip.getCategories());
        }
        return item;
    }

    /** Removes items by id (across the user's trips). Returns the ids that were not found. */
    public List<String> removeItems(String userId, List<String> itemIds) {
        Set<String> remaining = new LinkedHashSet<>(itemIds);
        for (PackingTrip trip : packingTripRepository.findByUser(userId)) {
            boolean changed = false;
            for (PackingCategory category : trip.getCategories()) {
                List<PackingItem> kept = new ArrayList<>();
                for (PackingItem item : category.getItems()) {
                    if (item.getId() != null && remaining.remove(item.getId())) {
                        changed = true;
                    } else {
                        kept.add(item);
                    }
                }
                category.setItems(kept);
            }
            if (changed) {
                trip.setUpdatedAt(null);
                packingTripRepository.save(trip);
            }
            if (remaining.isEmpty()) {
                break;
            }
        }
        return List.copyOf(remaining);
    }

    /** Unchecks every item, keeping items, categories, date and note. */
    public PackingTrip clearChecks(String userId, String tripId) {
        PackingTrip trip = getTrip(userId, tripId);
        trip.getCategories().forEach(c -> c.getItems().forEach(i -> i.setChecked(false)));
        trip.setUpdatedAt(null);
        packingTripRepository.save(trip);
        return trip;
    }

    private PackingTrip requireTripContainingItem(String userId, String itemId) {
        return packingTripRepository.findByUser(userId).stream()
                .filter(t -> findItem(t, itemId).isPresent())
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "Packing item not found: " + itemId));
    }

    private static Optional<PackingItem> findItem(PackingTrip trip, String itemId) {
        return trip.getCategories().stream()
                .flatMap(c -> c.getItems().stream())
                .filter(i -> itemId.equals(i.getId()))
                .findFirst();
    }

    /** Assigns ids to items stored before ids existed, and saves if any were missing. */
    private void ensureItemIds(PackingTrip trip) {
        boolean changed = false;
        for (PackingCategory category : trip.getCategories()) {
            for (PackingItem item : category.getItems()) {
                if (item.getId() == null) {
                    item.setId(PackingItem.newId());
                    changed = true;
                }
            }
        }
        if (changed) {
            packingTripRepository.save(trip);
        }
    }

    private static List<PackingCategory> mutableCopy(List<PackingCategory> categories) {
        List<PackingCategory> copy = new ArrayList<>();
        for (PackingCategory c : categories) {
            copy.add(new PackingCategory(c.getCategory(), new ArrayList<>(c.getItems())));
        }
        return copy;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private PackingTrip newTrip(String userId, Location location, Season season, String tripDate) {
        return saveNewTrip(userId, location, season, tripDate, generateCategories(userId, location, season));
    }

    /**
     * Before trips existed, the single per-season list (now the default list)
     * held the user's in-progress checklist. Carry it over as-is, checked
     * state included, the first time trips are listed for that season.
     */
    private PackingTrip createFirstTrip(String userId, Location location, Season season) {
        PackingList legacy = packingListRepository.findById(PackingListRepository.idFor(userId, location.getId(), season));
        if (legacy == null || legacy.getCategories().isEmpty()) {
            return newTrip(userId, location, season, null);
        }
        return saveNewTrip(userId, location, season, null, legacy.getCategories());
    }

    private PackingTrip saveNewTrip(String userId, Location location, Season season, String tripDate, List<PackingCategory> categories) {
        PackingTrip trip = new PackingTrip();
        trip.setUserId(userId);
        trip.setLocationId(location.getId());
        trip.setSeason(season);
        trip.setTripDate(tripDate);
        trip.setCategories(categories);
        return packingTripRepository.save(trip);
    }

    /** Templates for the location type, plus everything ever added to this location+season's default list. */
    private List<PackingCategory> generateCategories(String userId, Location location, Season season) {
        Map<String, List<String>> names = new LinkedHashMap<>();
        for (var template : categoryTemplateService.listForLocationType(userId, location.getType())) {
            names.put(template.category(), new ArrayList<>(template.items()));
        }
        PackingList defaults = packingListRepository.findById(PackingListRepository.idFor(userId, location.getId(), season));
        if (defaults != null) {
            defaults.getMovedOut().forEach((category, moved) -> {
                if (names.containsKey(category)) {
                    names.get(category).removeIf(name -> containsName(moved, name));
                }
            });
            for (PackingCategory category : defaults.getCategories()) {
                List<String> items = names.computeIfAbsent(category.getCategory(), k -> new ArrayList<>());
                for (PackingItem item : category.getItems()) {
                    if (!containsName(items, item.getName())) {
                        items.add(item.getName());
                    }
                }
            }
        }

        List<InventoryItem> inventory = inventoryItemRepository.findByLocation(userId, location.getId());
        List<PackingCategory> categories = new ArrayList<>();
        names.forEach((category, itemNames) -> {
            List<PackingItem> items = new ArrayList<>();
            for (String name : itemNames) {
                InventoryItem match = findMatch(name, inventory);
                items.add(new PackingItem(name, match != null, match != null ? match.getId() : null));
            }
            categories.add(new PackingCategory(category, items));
        });
        return categories;
    }

    private record Move(String name, String from, String to) {
    }

    /**
     * Items (by id) that changed category. If the old category is gone the
     * category was renamed or removed, which doesn't count as moving its items.
     */
    private static List<Move> findMoves(List<PackingCategory> before, List<PackingCategory> after) {
        Map<String, String> categoryBefore = new HashMap<>();
        before.forEach(c -> c.getItems().forEach(i -> categoryBefore.put(i.getId(), c.getCategory())));
        Set<String> remaining = new HashSet<>();
        after.forEach(c -> remaining.add(c.getCategory()));

        List<Move> moves = new ArrayList<>();
        for (PackingCategory category : after) {
            for (PackingItem item : category.getItems()) {
                String from = categoryBefore.get(item.getId());
                if (from != null && !from.equals(category.getCategory()) && remaining.contains(from)) {
                    moves.add(new Move(item.getName(), from, category.getCategory()));
                }
            }
        }
        return moves;
    }

    private void mergeIntoDefault(String userId, String locationId, Season season, List<PackingCategory> categories) {
        mergeIntoDefault(userId, locationId, season, categories, List.of());
    }

    /** Adds categories/items the default list doesn't have yet. Only removes an item from a category it was moved out of. */
    private void mergeIntoDefault(String userId, String locationId, Season season, List<PackingCategory> categories, List<Move> moves) {
        String id = PackingListRepository.idFor(userId, locationId, season);
        PackingList defaults = packingListRepository.findById(id);
        if (defaults == null) {
            defaults = new PackingList();
            defaults.setId(id);
            defaults.setUserId(userId);
            defaults.setLocationId(locationId);
            defaults.setSeason(season);
        }

        List<PackingCategory> merged = new ArrayList<>();
        for (PackingCategory category : defaults.getCategories()) {
            merged.add(new PackingCategory(category.getCategory(), new ArrayList<>(category.getItems())));
        }
        Map<String, List<String>> movedOut = new HashMap<>();
        defaults.getMovedOut().forEach((category, names) -> movedOut.put(category, new ArrayList<>(names)));
        for (Move move : moves) {
            merged.stream()
                    .filter(c -> c.getCategory().equals(move.from()))
                    .forEach(c -> c.getItems().removeIf(i -> containsName(List.of(move.name()), i.getName())));
            List<String> movedFrom = movedOut.computeIfAbsent(move.from(), k -> new ArrayList<>());
            if (!containsName(movedFrom, move.name())) {
                movedFrom.add(move.name());
            }
            movedOut.getOrDefault(move.to(), new ArrayList<>()).removeIf(n -> containsName(List.of(move.name()), n));
        }
        boolean changed = !moves.isEmpty();
        for (PackingCategory category : categories) {
            List<String> movedElsewhere = movedOut.getOrDefault(category.getCategory(), List.of());
            PackingCategory target = merged.stream()
                    .filter(c -> c.getCategory().equals(category.getCategory()))
                    .findFirst()
                    .orElse(null);
            if (target == null) {
                target = new PackingCategory(category.getCategory(), new ArrayList<>());
                merged.add(target);
                changed = true;
            }
            for (PackingItem item : category.getItems()) {
                List<String> existing = target.getItems().stream().map(PackingItem::getName).toList();
                if (!containsName(existing, item.getName()) && !containsName(movedElsewhere, item.getName())) {
                    target.getItems().add(new PackingItem(item.getName(), false, null));
                    changed = true;
                }
            }
        }
        if (!changed) {
            return;
        }
        defaults.setCategories(merged);
        defaults.setMovedOut(movedOut);
        defaults.setUpdatedAt(null);
        packingListRepository.save(defaults);
    }

    private static boolean containsName(List<String> names, String name) {
        return names.stream().anyMatch(n -> n.trim().equalsIgnoreCase(name.trim()));
    }

    private static boolean isPast(PackingTrip trip, LocalDate today) {
        return trip.getTripDate() != null && LocalDate.parse(trip.getTripDate()).isBefore(today);
    }

    /**
     * Checked items can't be used here: generated lists already have items
     * checked when they match the inventory. Both timestamps are set by the
     * same write on creation, so they only differ once the trip is edited.
     */
    private static boolean isStarted(PackingTrip trip) {
        boolean edited = trip.getCreatedAt() != null && trip.getUpdatedAt() != null
                && trip.getUpdatedAt().after(trip.getCreatedAt());
        return trip.getTripDate() != null || edited;
    }

    private static InventoryItem findMatch(String templateItemName, List<InventoryItem> inventory) {
        for (InventoryItem item : inventory) {
            if (ItemNameMatcher.matches(templateItemName, item.getName())) {
                return item;
            }
        }
        return null;
    }

    private Location requireOwnedLocation(String userId, String locationId) {
        Location location = locationRepository.findById(locationId);
        if (location == null) {
            throw new ResponseStatusException(NOT_FOUND, "Location not found");
        }
        if (!location.getUserId().equals(userId)) {
            throw new ResponseStatusException(FORBIDDEN, "Not your location");
        }
        return location;
    }

    private PackingTrip requireOwnedTrip(String userId, String tripId) {
        PackingTrip trip = packingTripRepository.findById(tripId);
        if (trip == null) {
            throw new ResponseStatusException(NOT_FOUND, "Packing list not found");
        }
        if (!trip.getUserId().equals(userId)) {
            throw new ResponseStatusException(FORBIDDEN, "Not your packing list");
        }
        return trip;
    }

    private static PackingCategory fromDto(PackingCategoryDto dto) {
        List<PackingItem> items = dto.items().stream()
                .map(i -> new PackingItem(
                        i.id() == null || i.id().isBlank() ? PackingItem.newId() : i.id(),
                        i.name(), i.checked(), i.quantity(), blankToNull(i.note()), i.inventoryItemId()))
                .toList();
        return new PackingCategory(dto.category(), items);
    }

    private static PackingTripResponse toResponse(PackingTrip trip, LocalDate today) {
        List<PackingCategoryDto> categories = trip.getCategories().stream()
                .map(c -> new PackingCategoryDto(
                        c.getCategory(),
                        c.getItems().stream()
                                .map(i -> new PackingItemDto(i.getId(), i.getName(), i.isChecked(),
                                        i.getQuantity(), i.getNote(), i.getSourceInventoryItemId()))
                                .toList()
                ))
                .toList();
        return new PackingTripResponse(
                trip.getId(),
                trip.getLocationId(),
                trip.getSeason().name(),
                trip.getTripDate(),
                trip.getNote(),
                isPast(trip, today),
                categories
        );
    }
}
