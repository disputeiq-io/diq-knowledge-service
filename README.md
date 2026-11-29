# diq-knowledge-service

Card network rulebook and tenant playbook ingestion microservice providing hybrid vector (`pgvector`) + lexical (`BM25` / FTS) retrieval fused via Reciprocal Rank Fusion (RRF) for **DisputeIQ**.

- **Default Port**: `8084`
- **Endpoints**:
  - `POST /api/v1/knowledge/sources`: Ingest, PII-scrub, chunk, and embed tenant playbook rules.
  - `POST /api/v1/knowledge/search`: Hybrid dense + sparse Reciprocal Rank Fusion search across rulebooks and tenant playbooks.
  - `GET /api/v1/knowledge/chunks`: List stored knowledge chunks for the active tenant/global rulebook.
  - `GET /api/v1/system/info`: Service & Java 21 virtual-thread telemetry.

## Build & Verify

```powershell
Set-Location D:\Projects\disputeiq\diq-knowledge-service
.\gradlew.bat check --no-daemon
```
