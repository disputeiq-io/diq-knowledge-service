package io.disputeiq.knowledge.domain;

/** Domain port for generating fixed-dimension L2-normalized text embeddings. */
public interface TextEmbeddingPort {

    double[] embed(String text);

    String providerName();
}
