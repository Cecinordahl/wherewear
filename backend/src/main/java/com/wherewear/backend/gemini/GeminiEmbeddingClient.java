package com.wherewear.backend.gemini;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;

/**
 * Text embeddings via Gemini's batchEmbedContents (free tier, same
 * GEMINI_API_KEY as the import features). Used by SemanticSearchService.
 */
@Component
public class GeminiEmbeddingClient implements EmbeddingClient {

    /** batchEmbedContents accepts at most 100 requests per call. */
    static final int MAX_BATCH = 100;

    private final GeminiHttp http;
    private final String model;
    private final int dimensions;

    public GeminiEmbeddingClient(GeminiHttp http,
                                 @Value("${wherewear.gemini.embedding-model}") String model,
                                 @Value("${wherewear.gemini.embedding-dimensions}") int dimensions) {
        this.http = http;
        this.model = model;
        this.dimensions = dimensions;
    }

    @Override
    public String modelId() {
        return model + "@" + dimensions;
    }

    @Override
    public List<float[]> embed(List<String> texts, Purpose purpose) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += MAX_BATCH) {
            vectors.addAll(embedBatch(texts.subList(start, Math.min(start + MAX_BATCH, texts.size())), purpose));
        }
        return vectors;
    }

    private List<float[]> embedBatch(List<String> texts, Purpose purpose) {
        ObjectNode root = http.newBody();
        ArrayNode requests = root.putArray("requests");
        for (String text : texts) {
            ObjectNode request = requests.addObject();
            request.put("model", "models/" + model);
            request.putObject("content").putArray("parts").addObject().put("text", text);
            request.put("taskType", purpose == Purpose.QUERY ? "RETRIEVAL_QUERY" : "RETRIEVAL_DOCUMENT");
            request.put("outputDimensionality", dimensions);
        }

        JsonNode embeddings = http.post(model, "batchEmbedContents", root, Duration.ofSeconds(30)).path("embeddings");
        if (!embeddings.isArray() || embeddings.size() != texts.size()) {
            throw new ResponseStatusException(BAD_GATEWAY, "Gemini returned an unexpected embedding response");
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (JsonNode embedding : embeddings) {
            JsonNode values = embedding.path("values");
            float[] vector = new float[values.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) values.get(i).asDouble();
            }
            vectors.add(vector);
        }
        return vectors;
    }
}
