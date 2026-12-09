# diq-knowledge-service

Card network (`CARDNET_SYNTH` / `RULE-CN-*`) rulebook and tenant playbook ingestion microservice providing hybrid vector (`pgvector`) + lexical (`BM25` / FTS) retrieval fused via Reciprocal Rank Fusion (RRF) for **DisputeIQ**.

- **Default Port**: `8084`
- **Endpoints**:
  - `POST /api/v1/knowledge/sources`: Ingest, PII-scrub, chunk, and embed tenant playbook rules.
  - `POST /api/v1/knowledge/search`: Hybrid dense + sparse Reciprocal Rank Fusion search across rulebooks and tenant playbooks.
  - `GET /api/v1/knowledge/chunks`: List stored knowledge chunks for the active tenant/global rulebook.
  - `GET /api/v1/system/info`: Service & Java 21 virtual-thread telemetry.

## Embedding Provider Configuration (`diq.ai`)

By default, `TextEmbeddingPort` (`HttpTextEmbeddingAdapter`) runs in `deterministic` mode using `DeterministicEmbeddingGenerator` (64 dimensions). Optionally enable an external provider (`ollama` via `/api/embeddings` or `openai` via `/v1/embeddings`), with deterministic 64-dim projection, L2 normalization, and automatic fallback on timeouts, HTTP errors, or invalid vectors:

- `DIQ_AI_EMBEDDING_PROVIDER` (default: `deterministic`; supports `deterministic`, `ollama`, `openai`)
- `DIQ_AI_EMBEDDING_BASE_URL` (default: `http://localhost:11434`)
- `DIQ_AI_EMBEDDING_MODEL` (default: `nomic-embed-text`)
- `DIQ_AI_API_KEY` (default: empty; sent as Bearer token when `openai` is selected)
- `DIQ_AI_EMBEDDING_TIMEOUT_SECONDS` (default: `10`)

## Build & Verify

```powershell
Set-Location D:\Projects\disputeiq\diq-knowledge-service
.\gradlew.bat spotlessApply check bootJar --no-daemon
```

## Helm Chart

Kubernetes & Istio ambient mesh manifests live under [`chart/`](chart/Chart.yaml) (port `8084`, `AuthorizationPolicy` allowing `diq-gateway` and `diq-agent-service`):

```powershell
Set-Location D:\Projects\disputeiq\diq-knowledge-service
helm dependency build chart
helm lint chart
helm template diq-knowledge-service chart
```
