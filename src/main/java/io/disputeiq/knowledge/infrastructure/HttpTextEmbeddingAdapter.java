package io.disputeiq.knowledge.infrastructure;

import io.disputeiq.knowledge.domain.TextEmbeddingPort;
import io.disputeiq.platform.ai.DeterministicEmbeddingGenerator;
import io.disputeiq.platform.privacy.PiiRedactor;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Infrastructure adapter implementing {@link TextEmbeddingPort} using Ollama ({@code
 * /api/embeddings}) or OpenAI-compatible ({@code /v1/embeddings}) HTTP APIs, projecting and
 * L2-normalizing vectors to 64 dimensions with automatic fallback to {@link
 * DeterministicEmbeddingGenerator}.
 */
public class HttpTextEmbeddingAdapter implements TextEmbeddingPort {

    private static final Logger LOG = LoggerFactory.getLogger(HttpTextEmbeddingAdapter.class);
    private static final int TARGET_DIMENSIONS = DeterministicEmbeddingGenerator.DIMENSIONS;
    private static final double MIN_NORM = 1e-12d;

    private final EmbeddingProviderProperties properties;
    private final DeterministicEmbeddingGenerator fallbackGenerator;
    private final PiiRedactor piiRedactor;
    private final RestClient restClient;
    private final String normalizedProvider;

    public HttpTextEmbeddingAdapter(
            EmbeddingProviderProperties properties,
            DeterministicEmbeddingGenerator fallbackGenerator) {
        this(properties, fallbackGenerator, new PiiRedactor(), RestClient.builder());
    }

    public HttpTextEmbeddingAdapter(
            EmbeddingProviderProperties properties,
            DeterministicEmbeddingGenerator fallbackGenerator,
            RestClient.Builder restClientBuilder) {
        this(properties, fallbackGenerator, new PiiRedactor(), restClientBuilder);
    }

    public HttpTextEmbeddingAdapter(
            EmbeddingProviderProperties properties,
            DeterministicEmbeddingGenerator fallbackGenerator,
            PiiRedactor piiRedactor,
            RestClient.Builder restClientBuilder) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.fallbackGenerator =
                Objects.requireNonNull(fallbackGenerator, "fallbackGenerator must not be null");
        this.piiRedactor = Objects.requireNonNull(piiRedactor, "piiRedactor must not be null");
        Objects.requireNonNull(restClientBuilder, "restClientBuilder must not be null");
        this.normalizedProvider = normalizeProvider(properties.embeddingProvider());

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofSeconds(properties.timeoutSeconds());
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        this.restClient =
                restClientBuilder
                        .baseUrl(stripTrailingSlash(properties.embeddingBaseUrl()))
                        .requestFactory(requestFactory)
                        .build();
    }

    @Override
    public double[] embed(String text) {
        String safeText = text == null ? "" : piiRedactor.redact(text).redactedText();
        if ("deterministic".equals(normalizedProvider) || safeText.isBlank()) {
            return fallbackGenerator.embed(safeText);
        }
        try {
            List<Double> raw =
                    "openai".equals(normalizedProvider)
                            ? fetchOpenAiEmbedding(safeText)
                            : fetchOllamaEmbedding(safeText);
            double[] projected = projectAndNormalize(raw);
            if (projected != null) {
                return projected;
            }
            LOG.warn(
                    "Embedding provider returned invalid or zero-norm vector; falling back to deterministic generator (provider={})",
                    normalizedProvider);
        } catch (RuntimeException ex) {
            LOG.warn(
                    "Embedding provider request failed; falling back to deterministic generator (provider={}, reason={})",
                    normalizedProvider,
                    ex.getClass().getSimpleName());
        }
        return fallbackGenerator.embed(safeText);
    }

    @Override
    public String providerName() {
        return normalizedProvider;
    }

    private List<Double> fetchOllamaEmbedding(String text) {
        OllamaEmbeddingResponse response =
                restClient
                        .post()
                        .uri("/api/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new OllamaEmbeddingRequest(properties.embeddingModel(), text))
                        .retrieve()
                        .body(OllamaEmbeddingResponse.class);
        return response == null ? null : response.embedding();
    }

    private List<Double> fetchOpenAiEmbedding(String text) {
        RestClient.RequestBodySpec request =
                restClient.post().uri("/v1/embeddings").contentType(MediaType.APPLICATION_JSON);
        if (!properties.apiKey().isBlank()) {
            request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey());
        }
        OpenAiEmbeddingResponse response =
                request.body(new OpenAiEmbeddingRequest(properties.embeddingModel(), text))
                        .retrieve()
                        .body(OpenAiEmbeddingResponse.class);
        if (response == null || response.data() == null || response.data().isEmpty()) {
            return null;
        }
        return response.data().getFirst().embedding();
    }

    static double[] projectAndNormalize(List<Double> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        double[] projected = new double[TARGET_DIMENSIONS];
        for (int i = 0; i < raw.size(); i++) {
            Double value = raw.get(i);
            if (value == null || !Double.isFinite(value)) {
                return null;
            }
            projected[i % TARGET_DIMENSIONS] += value;
        }
        return l2Normalize(projected);
    }

    private static double[] l2Normalize(double[] vector) {
        double normSq = 0.0d;
        for (double v : vector) {
            normSq += v * v;
        }
        double norm = Math.sqrt(normSq);
        if (!Double.isFinite(norm) || norm <= MIN_NORM) {
            return null;
        }
        double[] normalized = new double[vector.length];
        for (int i = 0; i < vector.length; i++) {
            normalized[i] = vector[i] / norm;
        }
        return normalized;
    }

    private static String normalizeProvider(String provider) {
        if (provider == null) {
            return "deterministic";
        }
        String normalized = provider.strip().toLowerCase(Locale.ROOT);
        if ("ollama".equals(normalized) || "openai".equals(normalized)) {
            return normalized;
        }
        return "deterministic";
    }

    private static String stripTrailingSlash(String baseUrl) {
        String trimmed = baseUrl.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private record OllamaEmbeddingRequest(String model, String prompt) {}

    private record OllamaEmbeddingResponse(List<Double> embedding) {}

    private record OpenAiEmbeddingRequest(String model, String input) {}

    private record OpenAiEmbeddingResponse(List<OpenAiEmbeddingData> data) {}

    private record OpenAiEmbeddingData(List<Double> embedding) {}
}
