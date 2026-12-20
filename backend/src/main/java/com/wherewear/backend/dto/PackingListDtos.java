package com.wherewear.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

public class PackingListDtos {

    private PackingListDtos() {
    }

    private static final String ISO_DATE = "\\d{4}-\\d{2}-\\d{2}";

    /**
     * id, quantity, note and inventoryItemId are optional so older clients
     * keep working; the web app round-trips them so saves don't drop them.
     */
    public record PackingItemDto(
            String id,
            @NotBlank String name,
            boolean checked,
            @Min(1) Integer quantity,
            @Size(max = 500) String note,
            String inventoryItemId
    ) {
    }

    public record PackingCategoryDto(
            @NotBlank String category,
            @NotNull @Valid List<PackingItemDto> items
    ) {
    }

    public record PackingTripResponse(
            String id,
            String locationId,
            String season,
            String tripDate,
            String note,
            boolean past,
            List<PackingCategoryDto> categories
    ) {
    }

    /** Upcoming/undated trips first (soonest first), then historic ones (newest first). */
    public record PackingTripsResponse(
            List<PackingTripResponse> active,
            List<PackingTripResponse> past
    ) {
    }

    public record CreatePackingTripRequest(
            @Pattern(regexp = ISO_DATE) String tripDate
    ) {
    }

    public record SavePackingTripRequest(
            @Pattern(regexp = ISO_DATE) String tripDate,
            @Size(max = 2000) String note,
            @NotNull @Valid List<PackingCategoryDto> categories
    ) {
    }
}
