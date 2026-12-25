import { api } from "./client";
import type {
  CategoryTemplate,
  CustomStore,
  InventoryItem,
  Location,
  LocationType,
  PackingTrip,
  PackingTrips,
  ProductCandidate,
  Season,
  SearchResult,
  ShoppingListItem,
} from "../types";

export const locationsApi = {
  list: () => api.get<Location[]>("/api/locations"),
  create: (name: string, type: LocationType, icon?: string | null) =>
    api.post<Location>("/api/locations", { name, type, icon: icon ?? null }),
  update: (id: string, name: string, type: LocationType, icon?: string | null) =>
    api.put<Location>(`/api/locations/${id}`, { name, type, icon: icon ?? null }),
  remove: (id: string) => api.delete<void>(`/api/locations/${id}`),
};

export const itemsApi = {
  listForLocation: (locationId: string) =>
    api.get<InventoryItem[]>(`/api/locations/${locationId}/items`),
  create: (locationId: string, category: string, name: string, brand?: string | null, photoDataUrl?: string | null) =>
    api.post<InventoryItem>("/api/items", {
      locationId,
      category,
      name,
      brand: brand ?? null,
      photoDataUrl: photoDataUrl ?? null,
    }),
  update: (id: string, category: string, name: string, brand?: string | null) =>
    api.put<InventoryItem>(`/api/items/${id}`, { category, name, brand: brand ?? null }),
  remove: (id: string) => api.delete<void>(`/api/items/${id}`),
  setPhoto: (id: string, sourceImageUrl: string) =>
    api.put<InventoryItem>(`/api/items/${id}/photo`, { sourceImageUrl }),
  setPhotoData: (id: string, photoDataUrl: string | null) =>
    api.put<InventoryItem>(`/api/items/${id}/photo-data`, { photoDataUrl }),
};

export const productLookupApi = {
  searchByText: (query: string, storeName?: string | null, storeUrl?: string | null) =>
    api.post<ProductCandidate[]>("/api/product-lookup/by-text", { query, storeName, storeUrl }),
  searchByPhoto: (file: File) => {
    const formData = new FormData();
    formData.append("file", file);
    return api.postForm<ProductCandidate[]>("/api/product-lookup/by-photo", formData);
  },
};

export const customStoresApi = {
  list: () => api.get<CustomStore[]>("/api/custom-stores"),
  create: (name: string, url: string | null) => api.post<CustomStore>("/api/custom-stores", { name, url }),
  remove: (id: string) => api.delete<void>(`/api/custom-stores/${id}`),
};

export const categoriesApi = {
  forLocationType: (locationType: LocationType) =>
    api.get<string[]>(`/api/categories?locationType=${locationType}`),
  create: (locationType: LocationType, name: string) =>
    api.post<string[]>("/api/categories", { locationType, name }),
};

export const categoryTemplatesApi = {
  forLocationType: (locationType: LocationType) =>
    api.get<CategoryTemplate[]>(`/api/category-templates?locationType=${locationType}`),
  updateItems: (locationType: LocationType, category: string, items: string[]) =>
    api.put<CategoryTemplate>(
      `/api/category-templates?locationType=${locationType}&category=${encodeURIComponent(category)}`,
      { items }
    ),
};

export const packingListsApi = {
  listStarted: () => api.get<PackingTrip[]>("/api/packing-lists/trips/started"),
  listTrips: (locationId: string, season: Season) =>
    api.get<PackingTrips>(`/api/packing-lists/${locationId}/${season}/trips`),
  createTrip: (locationId: string, season: Season, tripDate: string | null) =>
    api.post<PackingTrip>(`/api/packing-lists/${locationId}/${season}/trips`, { tripDate }),
  saveTrip: (trip: Pick<PackingTrip, "id" | "tripDate" | "note" | "categories">) =>
    api.put<PackingTrip>(`/api/packing-lists/trips/${trip.id}`, {
      tripDate: trip.tripDate,
      note: trip.note,
      categories: trip.categories,
    }),
  resetTrip: (tripId: string) => api.post<PackingTrip>(`/api/packing-lists/trips/${tripId}/reset`),
  deleteTrip: (tripId: string) => api.delete<void>(`/api/packing-lists/trips/${tripId}`),
};

export const searchApi = {
  search: (query: string) => api.get<SearchResult[]>(`/api/search?q=${encodeURIComponent(query)}`),
};

export interface ReceiptItemCandidate {
  name: string;
  category: string;
  brand: string | null;
}

export const receiptImportApi = {
  extract: (locationType: LocationType, file: File) => {
    const formData = new FormData();
    formData.append("file", file);
    return api.postForm<ReceiptItemCandidate[]>(
      `/api/receipt-import?locationType=${locationType}`,
      formData
    );
  },
};

export interface PhotoItemCandidate {
  name: string;
  category: string;
  brand: string | null;
}

export const photoImportApi = {
  identify: (locationType: LocationType, photo: Blob) => {
    const formData = new FormData();
    formData.append("file", photo, "photo.jpg");
    return api.postForm<PhotoItemCandidate>(`/api/photo-import?locationType=${locationType}`, formData);
  },
};

export interface ShoppingListItemInput {
  name: string;
  locationId: string | null;
  neededForLocationId: string | null;
  tripDate: string | null;
  leadTimeDays: number | null;
  storeName: string | null;
  storeUrl: string | null;
  productUrl: string | null;
}

export const shoppingListApi = {
  list: () => api.get<ShoppingListItem[]>("/api/shopping-list"),
  create: (input: ShoppingListItemInput) => api.post<ShoppingListItem>("/api/shopping-list", input),
  update: (id: string, input: ShoppingListItemInput) =>
    api.put<ShoppingListItem>(`/api/shopping-list/${id}`, input),
  setChecked: (id: string, checked: boolean) =>
    api.put<ShoppingListItem>(`/api/shopping-list/${id}/checked`, { checked }),
  remove: (id: string) => api.delete<void>(`/api/shopping-list/${id}`),
};
