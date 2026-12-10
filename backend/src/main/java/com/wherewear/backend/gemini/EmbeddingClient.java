package com.wherewear.backend.gemini;

import java.util.List;

/** Turns text into embedding vectors. Interface so search logic is testable without the network. */
public interface EmbeddingClient {

    enum Purpose { DOCUMENT, QUERY }

    /**
     * Identifies model + dimensionality. Stored with each vector so a model
     * change makes old vectors stale instead of silently incomparable.
     */
    String modelId();

    /** One vector per input text, in order. */
    List<float[]> embed(List<String> texts, Purpose purpose);
}
