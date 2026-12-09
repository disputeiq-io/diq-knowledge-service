package io.disputeiq.knowledge.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration properties for optional external embedding providers (Ollama / OpenAI). */
@ConfigurationProperties(prefix = "diq.ai")
public record EmbeddingProviderProperties(
        String embeddingProvider,
        String embeddingBaseUrl,
        String embeddingModel,
        String apiKey,
        int timeoutSeconds) {

    public EmbeddingProviderProperties {
        if (embeddingProvider == null || embeddingProvider.isBlank()) {
            embeddingProvider = "deterministic";
        } else {
            embeddingProvider = embeddingProvider.strip();
        }
        if (embeddingBaseUrl == null || embeddingBaseUrl.isBlank()) {
            embeddingBaseUrl = "http://localhost:11434";
        } else {
            embeddingBaseUrl = embeddingBaseUrl.strip();
        }
        if (embeddingModel == null || embeddingModel.isBlank()) {
            embeddingModel = "nomic-embed-text";
        } else {
            embeddingModel = embeddingModel.strip();
        }
        if (apiKey == null) {
            apiKey = "";
        } else {
            apiKey = apiKey.strip();
        }
        if (timeoutSeconds <= 0) {
            timeoutSeconds = 10;
        }
    }
}
