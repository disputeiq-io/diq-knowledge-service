package io.disputeiq.knowledge.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.sun.net.httpserver.HttpServer;
import io.disputeiq.knowledge.application.HybridKnowledgeSearchUseCase;
import io.disputeiq.knowledge.application.IngestKnowledgeCommand;
import io.disputeiq.knowledge.domain.KnowledgeChunk;
import io.disputeiq.knowledge.domain.KnowledgeChunkRepository;
import io.disputeiq.knowledge.domain.SourceType;
import io.disputeiq.knowledge.domain.TextEmbeddingPort;
import io.disputeiq.platform.ai.DeterministicEmbeddingGenerator;
import io.disputeiq.platform.privacy.PiiRedactor;
import io.disputeiq.platform.tenancy.TenantContext;
import io.disputeiq.platform.tenancy.TenantId;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class HttpTextEmbeddingAdapterTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void deterministicModeDelegatesWithoutHttpCalls() {
        DeterministicEmbeddingGenerator generator = new DeterministicEmbeddingGenerator();
        EmbeddingProviderProperties props =
                new EmbeddingProviderProperties(null, null, null, null, 0);
        HttpTextEmbeddingAdapter adapter = new HttpTextEmbeddingAdapter(props, generator);

        assertThat(adapter.providerName()).isEqualTo("deterministic");
        assertThat(props.embeddingProvider()).isEqualTo("deterministic");
        assertThat(props.embeddingBaseUrl()).isEqualTo("http://localhost:11434");
        assertThat(props.embeddingModel()).isEqualTo("nomic-embed-text");
        assertThat(props.apiKey()).isEmpty();
        assertThat(props.timeoutSeconds()).isEqualTo(10);

        double[] actual = adapter.embed("compelling evidence 3.0");
        double[] expected = generator.embed("compelling evidence 3.0");
        assertThat(actual).hasSize(DeterministicEmbeddingGenerator.DIMENSIONS);
        assertThat(actual).containsExactly(expected);
    }

    @Test
    void ollamaProviderParsesResponseProjectsTo64DimensionsAndNormalizesL2() throws IOException {
        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();

        StringBuilder vectorJson = new StringBuilder("[");
        for (int i = 0; i < 128; i++) {
            if (i > 0) {
                vectorJson.append(',');
            }
            vectorJson.append(i + 1.0d);
        }
        vectorJson.append(']');

        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
                "/api/embeddings",
                exchange -> {
                    capturedPath.set(exchange.getRequestURI().getPath());
                    capturedBody.set(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    byte[] response =
                            ("{\"embedding\":" + vectorJson + "}").getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(response);
                    }
                });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        EmbeddingProviderProperties props =
                new EmbeddingProviderProperties("ollama", baseUrl, "nomic-embed-text", "", 5);
        HttpTextEmbeddingAdapter adapter =
                new HttpTextEmbeddingAdapter(props, new DeterministicEmbeddingGenerator());

        assertThat(adapter.providerName()).isEqualTo("ollama");

        double[] first = adapter.embed("chargeback reason 10.4");
        double[] second = adapter.embed("chargeback reason 10.4");

        assertThat(capturedPath.get()).isEqualTo("/api/embeddings");
        assertThat(capturedBody.get())
                .contains("nomic-embed-text")
                .contains("chargeback reason 10.4");
        assertThat(first).hasSize(64);
        assertThat(first).containsExactly(second);
        assertThat(l2Norm(first)).isCloseTo(1.0d, within(1e-6));
    }

    @Test
    void openAiProviderParsesResponsePadsShortVectorTo64DimensionsAndSendsBearerToken()
            throws IOException {
        AtomicReference<String> capturedAuth = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();

        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
                "/v1/embeddings",
                exchange -> {
                    capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    capturedBody.set(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    byte[] response =
                            "{\"data\":[{\"embedding\":[3.0,4.0],\"index\":0,\"object\":\"embedding\"}]}"
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(response);
                    }
                });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/";
        EmbeddingProviderProperties props =
                new EmbeddingProviderProperties(
                        "openai", baseUrl, "text-embedding-3-small", "test-api-key", 5);
        HttpTextEmbeddingAdapter adapter =
                new HttpTextEmbeddingAdapter(props, new DeterministicEmbeddingGenerator());

        assertThat(adapter.providerName()).isEqualTo("openai");

        double[] vector = adapter.embed("proof of delivery signature");

        assertThat(capturedAuth.get()).isEqualTo("Bearer test-api-key");
        assertThat(capturedBody.get())
                .contains("text-embedding-3-small")
                .contains("proof of delivery signature");
        assertThat(vector).hasSize(64);
        assertThat(vector[0]).isCloseTo(0.6d, within(1e-6));
        assertThat(vector[1]).isCloseTo(0.8d, within(1e-6));
        assertThat(vector[2]).isEqualTo(0.0d);
        assertThat(l2Norm(vector)).isCloseTo(1.0d, within(1e-6));
    }

    @Test
    void fallsBackToDeterministicGeneratorOnServer500OrInvalidVector() throws IOException {
        DeterministicEmbeddingGenerator generator = new DeterministicEmbeddingGenerator();
        AtomicBoolean returnInvalid = new AtomicBoolean(false);

        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
                "/api/embeddings",
                exchange -> {
                    if (!returnInvalid.get()) {
                        byte[] err = "{\"error\":\"boom\"}".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(500, err.length);
                        try (OutputStream os = exchange.getResponseBody()) {
                            os.write(err);
                        }
                        return;
                    }
                    byte[] empty = "{\"embedding\":[]}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, empty.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(empty);
                    }
                });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        EmbeddingProviderProperties props =
                new EmbeddingProviderProperties("ollama", baseUrl, "nomic-embed-text", "", 5);
        HttpTextEmbeddingAdapter adapter = new HttpTextEmbeddingAdapter(props, generator);

        double[] expected = generator.embed("duplicate processing");
        assertThat(adapter.embed("duplicate processing")).containsExactly(expected);

        returnInvalid.set(true);
        assertThat(adapter.embed("duplicate processing")).containsExactly(expected);
        assertThat(HttpTextEmbeddingAdapter.projectAndNormalize(List.of(0.0d, 0.0d))).isNull();
        assertThat(HttpTextEmbeddingAdapter.projectAndNormalize(List.of(Double.NaN, 1.0d)))
                .isNull();
        assertThat(adapter.embed("   ")).containsExactly(generator.embed("   "));
    }

    @Test
    void fallsBackToDeterministicGeneratorOnReadTimeout() throws IOException {
        DeterministicEmbeddingGenerator generator = new DeterministicEmbeddingGenerator();
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
                "/api/embeddings",
                exchange -> {
                    try {
                        Thread.sleep(2_000L);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    byte[] ok = "{\"embedding\":[1.0,2.0]}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, ok.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(ok);
                    }
                });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        EmbeddingProviderProperties props =
                new EmbeddingProviderProperties("ollama", baseUrl, "nomic-embed-text", "", 1);
        HttpTextEmbeddingAdapter adapter = new HttpTextEmbeddingAdapter(props, generator);

        double[] expected = generator.embed("timeout fallback check");
        assertThat(adapter.embed("timeout fallback check")).containsExactly(expected);
    }

    @Test
    void legacyDeterministicUseCaseConstructorStillDelegatesToDeterministicGenerator() {
        DeterministicEmbeddingGenerator generator = new DeterministicEmbeddingGenerator();
        AtomicReference<KnowledgeChunk> saved = new AtomicReference<>();
        KnowledgeChunkRepository stubRepo =
                new KnowledgeChunkRepository() {
                    @Override
                    public KnowledgeChunk saveOrUpdate(KnowledgeChunk chunk) {
                        saved.set(chunk);
                        return chunk;
                    }

                    @Override
                    public Optional<KnowledgeChunk> findByTenantAndRuleCode(
                            TenantId tenantId, String ruleCode) {
                        return Optional.empty();
                    }

                    @Override
                    public List<KnowledgeChunk> findAccessibleByTenant(
                            TenantId tenantId, String reasonCode) {
                        return List.of();
                    }
                };
        HybridKnowledgeSearchUseCase useCase =
                new HybridKnowledgeSearchUseCase(
                        stubRepo,
                        new PiiRedactor(),
                        generator,
                        Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

        TenantId tenant = TenantId.random();
        AtomicReference<KnowledgeChunk> chunkRef = new AtomicReference<>();
        TenantContext.runWith(
                tenant,
                () ->
                        chunkRef.set(
                                useCase.ingest(
                                        new IngestKnowledgeCommand(
                                                "RULE-CN-TEST",
                                                "Test Rule",
                                                "CARDNET_SYNTH",
                                                "10.4",
                                                SourceType.TENANT_PLAYBOOK,
                                                "Root > Test",
                                                "Test content",
                                                false))));

        KnowledgeChunk chunk = chunkRef.get();
        assertThat(saved.get()).isEqualTo(chunk);
        assertThat(chunk.embedding()).hasSize(64);
        assertThat(TextEmbeddingPort.class).isInterface();
    }

    @Test
    void scrubsPanAndEmailBeforeOutboundOllamaAndOpenAiRequests() throws IOException {
        List<String> capturedBodies = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
                "/api/embeddings",
                exchange -> {
                    capturedBodies.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    byte[] response =
                            "{\"embedding\":[1.0,2.0,3.0]}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(response);
                    }
                });
        server.createContext(
                "/v1/embeddings",
                exchange -> {
                    capturedBodies.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
                    byte[] response =
                            "{\"data\":[{\"embedding\":[1.0,2.0,3.0],\"index\":0,\"object\":\"embedding\"}]}"
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(response);
                    }
                });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        String rawText = "Investigate card 4111-1111-1111-1111 for buyer@example.com";

        HttpTextEmbeddingAdapter ollamaAdapter =
                new HttpTextEmbeddingAdapter(
                        new EmbeddingProviderProperties(
                                "ollama", baseUrl, "nomic-embed-text", "", 5),
                        new DeterministicEmbeddingGenerator());
        ollamaAdapter.embed(rawText);

        HttpTextEmbeddingAdapter openAiAdapter =
                new HttpTextEmbeddingAdapter(
                        new EmbeddingProviderProperties(
                                "openai", baseUrl, "text-embedding-3-small", "secret-key", 5),
                        new DeterministicEmbeddingGenerator());
        openAiAdapter.embed(rawText);

        assertThat(capturedBodies).hasSize(2);
        for (String body : capturedBodies) {
            assertThat(body)
                    .doesNotContain("4111-1111-1111-1111")
                    .doesNotContain("buyer@example.com")
                    .contains("****-****-****-1111")
                    .contains("[REDACTED_EMAIL]");
        }
    }

    @Test
    void useCaseScrubsPanAndEmailBeforeCallingEmbeddingPortOnIngestAndSearch() {
        List<String> embeddedInputs = new CopyOnWriteArrayList<>();
        DeterministicEmbeddingGenerator generator = new DeterministicEmbeddingGenerator();
        TextEmbeddingPort capturingPort =
                new TextEmbeddingPort() {
                    @Override
                    public double[] embed(String text) {
                        embeddedInputs.add(text);
                        return generator.embed(text);
                    }

                    @Override
                    public String providerName() {
                        return "capturing";
                    }
                };
        List<KnowledgeChunk> storedChunks = new CopyOnWriteArrayList<>();
        KnowledgeChunkRepository stubRepo =
                new KnowledgeChunkRepository() {
                    @Override
                    public KnowledgeChunk saveOrUpdate(KnowledgeChunk chunk) {
                        storedChunks.add(chunk);
                        return chunk;
                    }

                    @Override
                    public Optional<KnowledgeChunk> findByTenantAndRuleCode(
                            TenantId tenantId, String ruleCode) {
                        return Optional.empty();
                    }

                    @Override
                    public List<KnowledgeChunk> findAccessibleByTenant(
                            TenantId tenantId, String reasonCode) {
                        return storedChunks;
                    }
                };
        HybridKnowledgeSearchUseCase useCase =
                new HybridKnowledgeSearchUseCase(
                        stubRepo,
                        new PiiRedactor(),
                        capturingPort,
                        Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

        TenantId tenant = TenantId.random();
        TenantContext.runWith(
                tenant,
                () -> {
                    useCase.ingest(
                            new IngestKnowledgeCommand(
                                    "RULE-4111-1111-1111-1111",
                                    "Case for buyer@example.com",
                                    "CARDNET_SYNTH",
                                    "4111-1111-1111-1111",
                                    SourceType.TENANT_PLAYBOOK,
                                    "Root > Test",
                                    "Card 4111-1111-1111-1111 email buyer@example.com",
                                    false));
                    useCase.hybridSearch(
                            "Search card 4111-1111-1111-1111 email buyer@example.com", null, 5);
                });

        assertThat(embeddedInputs).hasSize(2);
        for (String input : embeddedInputs) {
            assertThat(input)
                    .doesNotContain("4111-1111-1111-1111")
                    .doesNotContain("buyer@example.com")
                    .contains("****-****-****-1111")
                    .contains("[REDACTED_EMAIL]");
        }
    }

    private static double l2Norm(double[] vector) {
        double sum = 0.0d;
        for (double v : vector) {
            sum += v * v;
        }
        return Math.sqrt(sum);
    }
}
