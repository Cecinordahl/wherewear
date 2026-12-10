package com.wherewear.backend.repository;

import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.WriteBatch;
import com.wherewear.backend.model.ItemEmbedding;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;

@Repository
public class ItemEmbeddingRepository {

    private static final String COLLECTION = "itemEmbeddings";
    /** Firestore's per-batch write limit. */
    private static final int MAX_BATCH_WRITES = 500;

    private final Firestore firestore;

    public ItemEmbeddingRepository(Firestore firestore) {
        this.firestore = firestore;
    }

    public List<ItemEmbedding> findAllForUser(String userId) {
        try {
            return firestore.collection(COLLECTION).whereEqualTo("userId", userId).get().get()
                    .getDocuments().stream().map(d -> d.toObject(ItemEmbedding.class)).toList();
        } catch (InterruptedException | ExecutionException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to list embeddings for user " + userId, e);
        }
    }

    public void saveAll(List<ItemEmbedding> embeddings) {
        for (int start = 0; start < embeddings.size(); start += MAX_BATCH_WRITES) {
            WriteBatch batch = firestore.batch();
            for (ItemEmbedding embedding : embeddings.subList(start, Math.min(start + MAX_BATCH_WRITES, embeddings.size()))) {
                batch.set(firestore.collection(COLLECTION).document(embedding.getItemId()), embedding);
            }
            commit(batch);
        }
    }

    public void deleteAll(Collection<String> itemIds) {
        List<String> ids = List.copyOf(itemIds);
        for (int start = 0; start < ids.size(); start += MAX_BATCH_WRITES) {
            WriteBatch batch = firestore.batch();
            for (String id : ids.subList(start, Math.min(start + MAX_BATCH_WRITES, ids.size()))) {
                batch.delete(firestore.collection(COLLECTION).document(id));
            }
            commit(batch);
        }
    }

    private static void commit(WriteBatch batch) {
        try {
            batch.commit().get();
        } catch (InterruptedException | ExecutionException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to write embeddings", e);
        }
    }
}
