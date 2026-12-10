package com.wherewear.backend.gemini;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GeminiEmbeddingClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final GeminiHttp http = mock(GeminiHttp.class);
    private final GeminiEmbeddingClient client = new GeminiEmbeddingClient(http, "gemini-embedding-001", 768);

    @Test
    void buildsBatchRequestWithTaskTypeAndDimensionsAndParsesVectors() throws Exception {
        when(http.newBody()).thenAnswer(i -> mapper.createObjectNode());
        when(http.post(eq("gemini-embedding-001"), eq("batchEmbedContents"), any(), any())).thenReturn(mapper.readTree(
                "{\"embeddings\":[{\"values\":[0.1,0.2]},{\"values\":[0.3,0.4]}]}"));

        List<float[]> vectors = client.embed(List.of("Regnjakke", "Genser"), EmbeddingClient.Purpose.DOCUMENT);

        ArgumentCaptor<ObjectNode> body = ArgumentCaptor.forClass(ObjectNode.class);
        verify(http).post(eq("gemini-embedding-001"), eq("batchEmbedContents"), body.capture(), any());
        var first = body.getValue().get("requests").get(0);
        assertThat(first.get("model").asText()).isEqualTo("models/gemini-embedding-001");
        assertThat(first.at("/content/parts/0/text").asText()).isEqualTo("Regnjakke");
        assertThat(first.get("taskType").asText()).isEqualTo("RETRIEVAL_DOCUMENT");
        assertThat(first.get("outputDimensionality").asInt()).isEqualTo(768);
        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(1)).containsExactly(0.3f, 0.4f);
        assertThat(client.modelId()).isEqualTo("gemini-embedding-001@768");
    }

    @Test
    void queriesUseRetrievalQueryTaskType() throws Exception {
        when(http.newBody()).thenAnswer(i -> mapper.createObjectNode());
        when(http.post(any(), any(), any(), any())).thenReturn(mapper.readTree("{\"embeddings\":[{\"values\":[1]}]}"));

        client.embed(List.of("noe varmt"), EmbeddingClient.Purpose.QUERY);

        ArgumentCaptor<ObjectNode> body = ArgumentCaptor.forClass(ObjectNode.class);
        verify(http).post(any(), any(), body.capture(), any());
        assertThat(body.getValue().at("/requests/0/taskType").asText()).isEqualTo("RETRIEVAL_QUERY");
    }

    @Test
    void splitsIntoBatchesOfAtMost100() throws Exception {
        when(http.newBody()).thenAnswer(i -> mapper.createObjectNode());
        when(http.post(any(), any(), any(), any())).thenAnswer(invocation -> {
            int n = ((ObjectNode) invocation.getArgument(2)).get("requests").size();
            ObjectNode response = mapper.createObjectNode();
            var embeddings = response.putArray("embeddings");
            for (int i = 0; i < n; i++) embeddings.addObject().putArray("values").add(i);
            return response;
        });
        List<String> texts = new ArrayList<>(IntStream.range(0, 150).mapToObj(i -> "item " + i).toList());

        assertThat(client.embed(texts, EmbeddingClient.Purpose.DOCUMENT)).hasSize(150);
        verify(http, times(2)).post(any(), any(), any(), any());
    }

    @Test
    void rejectsResponseWithWrongNumberOfVectors() throws Exception {
        when(http.newBody()).thenAnswer(i -> mapper.createObjectNode());
        when(http.post(any(), any(), any(), any())).thenReturn(mapper.readTree("{\"embeddings\":[]}"));

        assertThatThrownBy(() -> client.embed(List.of("a"), EmbeddingClient.Purpose.QUERY))
                .isInstanceOf(ResponseStatusException.class);
    }
}
