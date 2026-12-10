package com.wherewear.backend.model;

import com.google.cloud.firestore.annotation.DocumentId;

import java.util.List;

/**
 * Derived search vector for one InventoryItem (document id = item id).
 * Kept in its own collection so searches don't load item photos, and so
 * it can be dropped and rebuilt at any time without touching user data.
 */
public class ItemEmbedding {

    @DocumentId
    private String itemId;
    private String userId;
    /** EmbeddingClient.modelId() at the time of embedding. */
    private String model;
    /** Hash of the embedded text; a mismatch means the item changed. */
    private String textHash;
    private List<Double> vector;

    public ItemEmbedding() {
    }

    public ItemEmbedding(String itemId, String userId, String model, String textHash, List<Double> vector) {
        this.itemId = itemId;
        this.userId = userId;
        this.model = model;
        this.textHash = textHash;
        this.vector = vector;
    }

    public String getItemId() { return itemId; }
    public void setItemId(String itemId) { this.itemId = itemId; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public String getTextHash() { return textHash; }
    public void setTextHash(String textHash) { this.textHash = textHash; }
    public List<Double> getVector() { return vector; }
    public void setVector(List<Double> vector) { this.vector = vector; }
}
