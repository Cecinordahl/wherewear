package com.wherewear.backend.semanticsearch;

import com.wherewear.backend.gemini.EmbeddingClient;
import com.wherewear.backend.gemini.EmbeddingClient.Purpose;
import com.wherewear.backend.model.InventoryItem;
import com.wherewear.backend.model.ItemEmbedding;
import com.wherewear.backend.model.Location;
import com.wherewear.backend.repository.InventoryItemRepository;
import com.wherewear.backend.repository.ItemEmbeddingRepository;
import com.wherewear.backend.repository.LocationRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Meaning-based search over a user's inventory ("noe varmt og pent" finds
 * the wool sweater even though no item is called that).
 *
 * Index strategy: lazy and self-healing. Each search first brings the user's
 * vectors up to date - embedding new or changed items, dropping vectors of
 * deleted ones - then ranks by cosine similarity in memory. At personal scale
 * (hundreds of items) that's cheap, needs no vector index to provision, and
 * nothing in the item write path has to know search exists.
 */
@Service
public class SemanticSearchService {

    public static final int MAX_LIMIT = 25;

    private final InventoryItemRepository itemRepository;
    private final LocationRepository locationRepository;
    private final ItemEmbeddingRepository embeddingRepository;
    private final EmbeddingClient embeddingClient;

    public SemanticSearchService(InventoryItemRepository itemRepository, LocationRepository locationRepository,
                                 ItemEmbeddingRepository embeddingRepository, EmbeddingClient embeddingClient) {
        this.itemRepository = itemRepository;
        this.locationRepository = locationRepository;
        this.embeddingRepository = embeddingRepository;
        this.embeddingClient = embeddingClient;
    }

    /**
     * @param locationId optional: restrict hits to one of the user's locations
     */
    public List<SemanticHit> search(String userId, String query, String locationId, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        Map<String, String> locationNames = new HashMap<>();
        for (Location location : locationRepository.findAllForUser(userId)) {
            locationNames.put(location.getId(), location.getName());
        }
        List<InventoryItem> items = itemRepository.findAllForUser(userId);
        Map<String, ItemEmbedding> vectors = syncIndex(userId, items, locationNames);

        float[] queryVector = embeddingClient.embed(List.of(query.trim()), Purpose.QUERY).get(0);
        return items.stream()
                .filter(item -> locationId == null || locationId.equals(item.getLocationId()))
                .filter(item -> vectors.containsKey(item.getId()))
                .map(item -> new SemanticHit(item, locationNames.get(item.getLocationId()),
                        cosine(queryVector, vectors.get(item.getId()).getVector())))
                .sorted(Comparator.comparingDouble(SemanticHit::score).reversed())
                .limit(Math.max(1, Math.min(limit, MAX_LIMIT)))
                .toList();
    }

    /** Embeds new/changed items, deletes orphaned vectors; returns the current vectors by item id. */
    private Map<String, ItemEmbedding> syncIndex(String userId, List<InventoryItem> items, Map<String, String> locationNames) {
        String model = embeddingClient.modelId();
        Map<String, ItemEmbedding> existing = embeddingRepository.findAllForUser(userId).stream()
                .collect(Collectors.toMap(ItemEmbedding::getItemId, Function.identity()));

        List<InventoryItem> stale = new ArrayList<>();
        List<String> staleTexts = new ArrayList<>();
        for (InventoryItem item : items) {
            String text = documentText(item, locationNames.get(item.getLocationId()));
            ItemEmbedding current = existing.get(item.getId());
            if (current == null || !model.equals(current.getModel()) || !hash(text).equals(current.getTextHash())) {
                stale.add(item);
                staleTexts.add(text);
            }
        }

        if (!stale.isEmpty()) {
            List<float[]> fresh = embeddingClient.embed(staleTexts, Purpose.DOCUMENT);
            List<ItemEmbedding> updated = new ArrayList<>(stale.size());
            for (int i = 0; i < stale.size(); i++) {
                ItemEmbedding embedding = new ItemEmbedding(stale.get(i).getId(), userId, model,
                        hash(staleTexts.get(i)), toList(fresh.get(i)));
                updated.add(embedding);
                existing.put(embedding.getItemId(), embedding);
            }
            embeddingRepository.saveAll(updated);
        }

        Set<String> liveIds = items.stream().map(InventoryItem::getId).collect(Collectors.toSet());
        List<String> orphans = existing.keySet().stream().filter(id -> !liveIds.contains(id)).toList();
        if (!orphans.isEmpty()) {
            embeddingRepository.deleteAll(orphans);
            orphans.forEach(existing::remove);
        }
        return existing;
    }

    /** What gets embedded. Location is included so "på hytta" style queries work. */
    static String documentText(InventoryItem item, String locationName) {
        StringBuilder text = new StringBuilder(Objects.requireNonNullElse(item.getName(), ""));
        if (item.getBrand() != null && !item.getBrand().isBlank()) {
            text.append(". Merke: ").append(item.getBrand());
        }
        if (item.getCategory() != null) {
            text.append(". Kategori: ").append(item.getCategory());
        }
        if (locationName != null) {
            text.append(". Sted: ").append(locationName);
        }
        return text.toString();
    }

    static double cosine(float[] a, List<Double> b) {
        if (b == null || a.length != b.size()) {
            return 0;
        }
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            double bi = b.get(i);
            dot += a[i] * bi;
            normA += a[i] * a[i];
            normB += bi * bi;
        }
        return (normA == 0 || normB == 0) ? 0 : dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static List<Double> toList(float[] vector) {
        List<Double> list = new ArrayList<>(vector.length);
        for (float value : vector) {
            list.add((double) value);
        }
        return list;
    }

    static String hash(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public record SemanticHit(InventoryItem item, String locationName, double score) {
    }
}
