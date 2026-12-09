package io.disputeiq.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.disputeiq.knowledge.api.IngestKnowledgeRequest;
import io.disputeiq.knowledge.api.KnowledgeChunkResponse;
import io.disputeiq.knowledge.api.KnowledgeListResponse;
import io.disputeiq.knowledge.api.KnowledgeSearchRequest;
import io.disputeiq.knowledge.domain.SourceType;
import io.disputeiq.platform.ai.DeterministicEmbeddingGenerator;
import io.disputeiq.platform.tenancy.TenantId;
import io.disputeiq.platform.web.CorrelationHeaders;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class KnowledgeControllerIntegrationTest {

    private static final List<String> CAPTURED_EMBEDDING_BODIES = new CopyOnWriteArrayList<>();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final DeterministicEmbeddingGenerator GENERATOR =
            new DeterministicEmbeddingGenerator();
    private static HttpServer embeddingServer;

    @DynamicPropertySource
    static void registerEmbeddingServerProperties(DynamicPropertyRegistry registry)
            throws IOException {
        if (embeddingServer == null) {
            embeddingServer = HttpServer.create(new InetSocketAddress(0), 0);
            embeddingServer.createContext(
                    "/api/embeddings",
                    exchange -> {
                        String body =
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8);
                        CAPTURED_EMBEDDING_BODIES.add(body);
                        JsonNode node = OBJECT_MAPPER.readTree(body);
                        String prompt = node.path("prompt").asText("");
                        double[] vector = GENERATOR.embed(prompt);
                        byte[] response =
                                OBJECT_MAPPER.writeValueAsBytes(
                                        java.util.Map.of("embedding", vector));
                        exchange.getResponseHeaders().add("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, response.length);
                        try (OutputStream os = exchange.getResponseBody()) {
                            os.write(response);
                        }
                    });
            embeddingServer.start();
        }
        registry.add("diq.ai.embedding-provider", () -> "ollama");
        registry.add(
                "diq.ai.embedding-base-url",
                () -> "http://localhost:" + embeddingServer.getAddress().getPort());
    }

    @AfterAll
    static void stopEmbeddingServer() {
        if (embeddingServer != null) {
            embeddingServer.stop(0);
            embeddingServer = null;
        }
    }

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private JdbcClient jdbcClient;

    @Test
    void searchesGlobalRulebookWithRrfMasksPiiOnIngestAndIsolatesTenantPlaybooks() {
        TenantId alpha = TenantId.random();
        TenantId beta = TenantId.random();

        // 1. Default seeded GLOBAL rulebook is readable by any valid tenant.
        ResponseEntity<KnowledgeListResponse> globalChunks =
                restTemplate.exchange(
                        "/api/v1/knowledge/chunks",
                        HttpMethod.GET,
                        withTenant(alpha, null),
                        KnowledgeListResponse.class);
        assertThat(globalChunks.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(globalChunks.getBody()).isNotNull();
        assertThat(globalChunks.getBody().items()).hasSizeGreaterThanOrEqualTo(5);

        // 2. Hybrid RRF search ranks 10.4 CE 3.0 first for device/IP fraud query.
        ResponseEntity<KnowledgeListResponse> ceSearch =
                restTemplate.exchange(
                        "/api/v1/knowledge/search",
                        HttpMethod.POST,
                        withTenant(
                                alpha,
                                new KnowledgeSearchRequest(
                                        "Compelling Evidence 3.0 two prior undisputed device fingerprint IP address",
                                        null,
                                        5)),
                        KnowledgeListResponse.class);
        assertThat(ceSearch.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ceSearch.getBody()).isNotNull();
        assertThat(ceSearch.getBody().items().get(0).ruleCode()).isEqualTo("RULE-CN-10.4-CE30");
        assertThat(ceSearch.getBody().items().get(0).rrfScore()).isGreaterThan(0.0d);

        // 3. Hybrid RRF search ranks 13.1 POD first for signed delivery query.
        ResponseEntity<KnowledgeListResponse> podSearch =
                restTemplate.exchange(
                        "/api/v1/knowledge/search",
                        HttpMethod.POST,
                        withTenant(
                                alpha,
                                new KnowledgeSearchRequest(
                                        "carrier Proof of Delivery AVS billing address recipient signature",
                                        "13.1-MERCHANDISE-NOT-RECEIVED",
                                        3)),
                        KnowledgeListResponse.class);
        assertThat(podSearch.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(podSearch.getBody()).isNotNull();
        assertThat(podSearch.getBody().items()).hasSize(1);
        assertThat(podSearch.getBody().items().get(0).ruleCode()).isEqualTo("RULE-CN-13.1-POD");

        // 4. Tenant Alpha ingests private playbook containing PAN + email -> masked before
        // DB/outbox.
        IngestKnowledgeRequest ingestReq =
                new IngestKnowledgeRequest(
                        "PLAYBOOK-ALPHA-CUSTOM",
                        "Alpha High-Value SaaS Renewal Playbook",
                        "CARDNET_SYNTH",
                        "10.4-CARD-ABSENT-FRAUD",
                        SourceType.TENANT_PLAYBOOK,
                        "Tenant Playbook > Alpha > SaaS",
                        "Attach SAML assertion for test card 4111-1111-1111-1111 and security@alpha-merchant.example.");
        ResponseEntity<KnowledgeChunkResponse> created =
                restTemplate.exchange(
                        "/api/v1/knowledge/sources",
                        HttpMethod.POST,
                        withTenant(alpha, ingestReq),
                        KnowledgeChunkResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();
        assertThat(created.getBody().content())
                .contains("****-****-****-1111")
                .contains("[REDACTED_EMAIL]")
                .doesNotContain("4111-1111-1111-1111")
                .doesNotContain("security@alpha-merchant.example");

        // Idempotent repeat of identical rule returns existing chunk; updated content updates row.
        ResponseEntity<KnowledgeChunkResponse> sameAgain =
                restTemplate.exchange(
                        "/api/v1/knowledge/sources",
                        HttpMethod.POST,
                        withTenant(alpha, ingestReq),
                        KnowledgeChunkResponse.class);
        assertThat(sameAgain.getBody()).isNotNull();
        assertThat(sameAgain.getBody().id()).isEqualTo(created.getBody().id());

        IngestKnowledgeRequest updatedReq =
                new IngestKnowledgeRequest(
                        "PLAYBOOK-ALPHA-CUSTOM",
                        "Alpha High-Value SaaS Renewal Playbook v2",
                        "CARDNET_SYNTH",
                        "10.4-CARD-ABSENT-FRAUD",
                        SourceType.TENANT_PLAYBOOK,
                        "Tenant Playbook > Alpha > SaaS",
                        "Attach SAML assertion, OAuth token log, and CE 3.0 fingerprint.");
        ResponseEntity<KnowledgeChunkResponse> updated =
                restTemplate.exchange(
                        "/api/v1/knowledge/sources",
                        HttpMethod.POST,
                        withTenant(alpha, updatedReq),
                        KnowledgeChunkResponse.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(updated.getBody()).isNotNull();
        assertThat(updated.getBody().title())
                .isEqualTo("Alpha High-Value SaaS Renewal Playbook v2");

        Integer outboxCount =
                jdbcClient
                        .sql(
                                "SELECT COUNT(*) FROM outbox_event WHERE tenant_id = :tenantId AND topic = 'knowledge.source.ingested.v1'")
                        .param("tenantId", alpha.value())
                        .query(Integer.class)
                        .single();
        assertThat(outboxCount).isEqualTo(2);

        // 5. Tenant Beta cannot see Tenant Alpha's private playbook in list or search.
        ResponseEntity<KnowledgeListResponse> alphaFiltered =
                restTemplate.exchange(
                        "/api/v1/knowledge/chunks?reasonCode=10.4-CARD-ABSENT-FRAUD",
                        HttpMethod.GET,
                        withTenant(alpha, null),
                        KnowledgeListResponse.class);
        assertThat(alphaFiltered.getBody()).isNotNull();
        assertThat(alphaFiltered.getBody().items())
                .extracting(KnowledgeChunkResponse::ruleCode)
                .contains("PLAYBOOK-ALPHA-CUSTOM");

        ResponseEntity<KnowledgeListResponse> betaFiltered =
                restTemplate.exchange(
                        "/api/v1/knowledge/chunks?reasonCode=10.4-CARD-ABSENT-FRAUD",
                        HttpMethod.GET,
                        withTenant(beta, null),
                        KnowledgeListResponse.class);
        assertThat(betaFiltered.getBody()).isNotNull();
        assertThat(betaFiltered.getBody().items())
                .extracting(KnowledgeChunkResponse::ruleCode)
                .doesNotContain("PLAYBOOK-ALPHA-CUSTOM")
                .contains("RULE-CN-10.4-CE30");
    }

    @Test
    void rejectsMissingTenantAndInvalidIngestPayloads() {
        ResponseEntity<ProblemDetail> missingTenant =
                restTemplate.getForEntity("/api/v1/knowledge/chunks", ProblemDetail.class);
        assertThat(missingTenant.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        HttpHeaders badHeaders = new HttpHeaders();
        badHeaders.set(CorrelationHeaders.TENANT_ID, "not-a-uuid");
        ResponseEntity<ProblemDetail> badTenant =
                restTemplate.exchange(
                        "/api/v1/knowledge/chunks",
                        HttpMethod.GET,
                        new HttpEntity<>(badHeaders),
                        ProblemDetail.class);
        assertThat(badTenant.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        TenantId tenant = TenantId.random();
        ResponseEntity<ProblemDetail> invalidBody =
                restTemplate.exchange(
                        "/api/v1/knowledge/sources",
                        HttpMethod.POST,
                        withTenant(
                                tenant,
                                new IngestKnowledgeRequest(
                                        " ", " ", " ", " ", SourceType.TENANT_PLAYBOOK, " ", " ")),
                        ProblemDetail.class);
        assertThat(invalidBody.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void scrubsPanAndEmailBeforeOutboundEmbeddingRequestsOnIngestAndSearch() {
        CAPTURED_EMBEDDING_BODIES.clear();
        TenantId tenant = TenantId.random();

        IngestKnowledgeRequest ingestReq =
                new IngestKnowledgeRequest(
                        "PLAYBOOK-4111-1111-1111-1111",
                        "Dispute playbook for buyer@example.com",
                        "CARDNET_SYNTH",
                        "4111-1111-1111-1111",
                        SourceType.TENANT_PLAYBOOK,
                        "Tenant Playbook > PII Check",
                        "Cardholder 4111-1111-1111-1111 contacted buyer@example.com.");
        ResponseEntity<KnowledgeChunkResponse> created =
                restTemplate.exchange(
                        "/api/v1/knowledge/sources",
                        HttpMethod.POST,
                        withTenant(tenant, ingestReq),
                        KnowledgeChunkResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<KnowledgeListResponse> searched =
                restTemplate.exchange(
                        "/api/v1/knowledge/search",
                        HttpMethod.POST,
                        withTenant(
                                tenant,
                                new KnowledgeSearchRequest(
                                        "Find rules for 4111-1111-1111-1111 and buyer@example.com",
                                        null,
                                        3)),
                        KnowledgeListResponse.class);
        assertThat(searched.getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(CAPTURED_EMBEDDING_BODIES).hasSizeGreaterThanOrEqualTo(2);
        for (String body : CAPTURED_EMBEDDING_BODIES) {
            assertThat(body)
                    .doesNotContain("4111-1111-1111-1111")
                    .doesNotContain("buyer@example.com")
                    .contains("****-****-****-1111")
                    .contains("[REDACTED_EMAIL]");
        }
    }

    @Test
    void preservesGoverningNetworkRulebookInTopKWhenTenantHasManyMatchingPlaybooks() {
        TenantId tenant = TenantId.random();
        String query = "no compelling evidence card absent fraud liability shift";

        for (int i = 1; i <= 7; i++) {
            IngestKnowledgeRequest playbook =
                    new IngestKnowledgeRequest(
                            "PLAYBOOK-10.4-CUSTOM-" + i,
                            "Custom No Compelling Evidence Card Absent Fraud Liability Shift Playbook "
                                    + i,
                            "CARDNET_SYNTH",
                            "10.4-CARD-ABSENT-FRAUD",
                            SourceType.TENANT_PLAYBOOK,
                            "Tenant Playbook > 10.4 > Variant " + i,
                            "No compelling evidence card absent fraud liability shift workflow step "
                                    + i
                                    + " for 10.4-CARD-ABSENT-FRAUD disputes.");
            ResponseEntity<KnowledgeChunkResponse> created =
                    restTemplate.exchange(
                            "/api/v1/knowledge/sources",
                            HttpMethod.POST,
                            withTenant(tenant, playbook),
                            KnowledgeChunkResponse.class);
            assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        }

        ResponseEntity<KnowledgeListResponse> searched =
                restTemplate.exchange(
                        "/api/v1/knowledge/search",
                        HttpMethod.POST,
                        withTenant(
                                tenant,
                                new KnowledgeSearchRequest(query, "10.4-CARD-ABSENT-FRAUD", 5)),
                        KnowledgeListResponse.class);

        assertThat(searched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(searched.getBody()).isNotNull();
        List<KnowledgeChunkResponse> items = searched.getBody().items();
        assertThat(items).hasSize(5);
        assertThat(items).extracting(KnowledgeChunkResponse::ruleCode).doesNotHaveDuplicates();
        assertThat(items)
                .anySatisfy(
                        item -> {
                            assertThat(item.sourceType()).isEqualTo(SourceType.NETWORK_RULEBOOK);
                            assertThat(item.ruleCode()).isEqualTo("RULE-CN-10.4-CE30");
                        });
    }

    private static <T> HttpEntity<T> withTenant(TenantId tenantId, T body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(CorrelationHeaders.TENANT_ID, tenantId.toString());
        return new HttpEntity<>(body, headers);
    }
}
