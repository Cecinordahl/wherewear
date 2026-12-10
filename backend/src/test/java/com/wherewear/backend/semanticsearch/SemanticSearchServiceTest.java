package com.wherewear.backend.semanticsearch;

import com.wherewear.backend.gemini.EmbeddingClient;
import com.wherewear.backend.model.InventoryItem;
import com.wherewear.backend.model.ItemEmbedding;
import com.wherewear.backend.model.Location;
import com.wherewear.backend.repository.InventoryItemRepository;
import com.wherewear.backend.repository.ItemEmbeddingRepository;
import com.wherewear.backend.repository.LocationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SemanticSearchServiceTest {

    private static final String USER = "uid-1";

    /**
     * Deterministic stand-in for Gemini: a bag-of-words vector over a tiny
     * vocabulary, so "varm" queries land near items mentioning "ull"/"genser".
     */
    static class FakeEmbeddingClient implements EmbeddingClient {
        static final List<List<String>> AXES = List.of(
                List.of("varm", "ull", "genser", "strikk"),
                List.of("regn", "vanntett", "regnjakke"),
                List.of("trening", "tights", "joggesko"),
                List.of("bergen"),
                List.of("hytto"));
        String model = "fake@5";
        final List<List<String>> calls = new ArrayList<>();

        @Override
        public String modelId() {
            return model;
        }

        @Override
        public List<float[]> embed(List<String> texts, Purpose purpose) {
            calls.add(List.copyOf(texts));
            return texts.stream().map(FakeEmbeddingClient::vector).toList();
        }

        static float[] vector(String text) {
            String lower = text.toLowerCase(Locale.ROOT);
            float[] v = new float[AXES.size()];
            for (int axis = 0; axis < AXES.size(); axis++) {
                for (String word : AXES.get(axis)) {
                    if (lower.contains(word)) v[axis] += 1;
                }
            }
            return v;
        }
    }

    private final InventoryItemRepository itemRepository = mock(InventoryItemRepository.class);
    private final LocationRepository locationRepository = mock(LocationRepository.class);
    private final ItemEmbeddingRepository embeddingRepository = mock(ItemEmbeddingRepository.class);
    private final FakeEmbeddingClient embeddingClient = new FakeEmbeddingClient();
    private final SemanticSearchService service =
            new SemanticSearchService(itemRepository, locationRepository, embeddingRepository, embeddingClient);

    private final InventoryItem sweater = item("i1", "loc-bergen", "Strikkegenser", "Selected", "Hverdagsklær");
    private final InventoryItem rainJacket = item("i2", "loc-bergen", "Regnjakke", null, "Yttertøy");
    private final InventoryItem tights = item("i3", "loc-hytto", "Treningstights", "H&M", "Trening");

    @BeforeEach
    void setUp() {
        when(locationRepository.findAllForUser(USER)).thenReturn(List.of(
                location("loc-bergen", "Bergen"), location("loc-hytto", "Hytto")));
        when(itemRepository.findAllForUser(USER)).thenReturn(List.of(sweater, rainJacket, tights));
        when(embeddingRepository.findAllForUser(USER)).thenReturn(List.of());
    }

    @Test
    void firstSearchEmbedsEverythingAndRanksByMeaning() {
        List<SemanticSearchService.SemanticHit> hits = service.search(USER, "noe varmt i ull", null, 10);

        assertThat(hits.get(0).item().getId()).isEqualTo("i1");
        assertThat(hits.get(0).locationName()).isEqualTo("Bergen");
        assertThat(embeddingClient.calls.get(0)).hasSize(3);
        verify(embeddingRepository).saveAll(anyList());
    }

    @Test
    void upToDateVectorsAreNotReEmbedded() {
        when(embeddingRepository.findAllForUser(USER)).thenReturn(List.of(
                stored(sweater, "Bergen"), stored(rainJacket, "Bergen"), stored(tights, "Hytto")));

        service.search(USER, "regn", null, 10);

        assertThat(embeddingClient.calls).hasSize(1); // the query only
        verify(embeddingRepository, never()).saveAll(anyList());
    }

    @Test
    void changedItemIsReEmbeddedAndOrphanDeleted() {
        ItemEmbedding orphan = new ItemEmbedding("gone", USER, "fake@5", "x", List.of(0d, 0d, 0d, 0d, 0d));
        ItemEmbedding outdatedSweater = stored(sweater, "Bergen");
        outdatedSweater.setTextHash("old");
        when(embeddingRepository.findAllForUser(USER)).thenReturn(List.of(
                outdatedSweater, stored(rainJacket, "Bergen"), stored(tights, "Hytto"), orphan));

        service.search(USER, "genser", null, 10);

        assertThat(embeddingClient.calls.get(0)).containsExactly(
                SemanticSearchService.documentText(sweater, "Bergen"));
        verify(embeddingRepository).deleteAll(List.of("gone"));
    }

    @Test
    void modelChangeMakesAllVectorsStale() {
        when(embeddingRepository.findAllForUser(USER)).thenReturn(List.of(
                stored(sweater, "Bergen"), stored(rainJacket, "Bergen"), stored(tights, "Hytto")));
        embeddingClient.model = "fake@other";

        service.search(USER, "regn", null, 10);

        assertThat(embeddingClient.calls.get(0)).hasSize(3);
    }

    @Test
    void locationFilterAndLimitApply() {
        List<SemanticSearchService.SemanticHit> hits = service.search(USER, "trening", "loc-bergen", 1);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).item().getLocationId()).isEqualTo("loc-bergen");
    }

    @Test
    void savedVectorsCarryModelAndTextHash() {
        service.search(USER, "regn", null, 10);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ItemEmbedding>> saved = ArgumentCaptor.forClass(List.class);
        verify(embeddingRepository).saveAll(saved.capture());
        ItemEmbedding first = saved.getValue().get(0);
        assertThat(first.getModel()).isEqualTo("fake@5");
        assertThat(first.getUserId()).isEqualTo(USER);
        assertThat(first.getTextHash()).isEqualTo(
                SemanticSearchService.hash(SemanticSearchService.documentText(sweater, "Bergen")));
    }

    @Test
    void blankQueryDoesNothing() {
        assertThat(service.search(USER, "  ", null, 10)).isEmpty();
        assertThat(embeddingClient.calls).isEmpty();
    }

    @Test
    void cosineHandlesMismatchAndZeroVectors() {
        assertThat(SemanticSearchService.cosine(new float[]{1, 0}, List.of(1d, 0d))).isEqualTo(1.0);
        assertThat(SemanticSearchService.cosine(new float[]{1, 0}, List.of(1d))).isZero();
        assertThat(SemanticSearchService.cosine(new float[]{0, 0}, List.of(1d, 0d))).isZero();
    }

    private ItemEmbedding stored(InventoryItem item, String locationName) {
        String text = SemanticSearchService.documentText(item, locationName);
        List<Double> vector = new ArrayList<>();
        for (float value : FakeEmbeddingClient.vector(text)) vector.add((double) value);
        return new ItemEmbedding(item.getId(), USER, "fake@5", SemanticSearchService.hash(text), vector);
    }

    private static InventoryItem item(String id, String locationId, String name, String brand, String category) {
        InventoryItem item = new InventoryItem();
        item.setId(id);
        item.setUserId(USER);
        item.setLocationId(locationId);
        item.setName(name);
        item.setBrand(brand);
        item.setCategory(category);
        return item;
    }

    private static Location location(String id, String name) {
        Location location = new Location();
        location.setId(id);
        location.setName(name);
        location.setUserId(USER);
        return location;
    }
}
