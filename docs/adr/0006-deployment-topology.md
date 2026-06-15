# ADR-006 — Deployment Topology: Monorepo, Two Cloud Run Services

**Status:** Accepted

## Context

The system has two distinct runtime components: a JVM backend (Spring Boot) and a static frontend (React/Vite). Both need to be deployed and publicly accessible.

## Decision

**Monorepo** with two Cloud Run services:
- `devrag-api` — JVM image (`eclipse-temurin:25-jre`), built from `backend/Dockerfile`
- `devrag-ui` — nginx image, built from `frontend/Dockerfile` (day 7)

**CI/CD:** Single GitHub Actions workflow builds both images on push to `main` and deploys with `gcloud run deploy` (run twice, once per service).

**CORS:** The allowed origin for `devrag-api` is injected via `CORS_ALLOWED_ORIGIN` env var — computed post-deploy from the `devrag-ui` Cloud Run URL. One workflow step computes the UI URL and patches the API service config.

**Secrets:** All credentials via `gcloud run deploy --set-secrets` (Secret Manager). No secrets in image or repo.

## Consequences

- Two Cloud Run services means two cold-start surfaces — CDS archive in the JVM image mitigates API startup time.
- CORS URL coupling is broken by environment-driven configuration — no hardcoded URLs in source.
- Free tier Cloud Run is sufficient for demo traffic; scale-to-zero by default.
- Frontend is a separate Cloud Run service, not served by the Spring Boot app — clean separation, standard nginx image.

## Day 7→8 amendment — Cloud Run statefulness (ADR-016)

Day 7 (ADR-015 D7.7 / ADR-004) documented chat memory as process-local and ephemeral —
"Cloud Run scale-to-zero loses memory by design." ADR-016 makes the **cloud** profile's chat
memory durable (Redis), which reverses that policy for cloud and adds a networking component to
this topology.

- **Statefulness reversal.** Cloud memory now **survives scale-to-zero** and restarts (until its
  TTL expires). The earlier "lost by design" policy described the in-memory / `local` default
  only — that is still true on `local`, and no longer true on `cloud`. (ADR-004 / ADR-015's
  no-persistence note now applies to the `local` profile only.)
- **Managed Redis: Redis Cloud free tier.** GCP Memorystore was the original plan but **cannot host
  `RedisChatMemoryRepository`** — that repo needs RedisJSON + RediSearch, and Memorystore's `FT.*`
  supports HASH + VECTOR only (no JSON indexing); see ADR-016's post-acceptance finding. Redis Cloud
  free tier provides RedisJSON + RediSearch at no cost. **No per-hour Memorystore cost, nothing to
  tear down after the Loom.**
- **Networking: public TLS endpoint — no VPC connector.** Redis Cloud is reached over its public
  `rediss://` endpoint (TLS + auth), so the Serverless VPC Access connector is **dropped** as a
  topology component. One fewer deploy step and failure surface.
- **Scope otherwise unchanged.** Still two Cloud Run services (`devrag-api`, `devrag-ui`),
  Secret Manager for credentials, env-driven CORS. The Redis connection is injected as
  `REDIS_URL` (a `rediss://` URL) via Secret Manager like every other credential (invariant 4).

**Cross-reference:** ADR-016 (durable chat memory) for the application-side wiring; ADR-004 /
ADR-015 for the original ephemeral policy this amendment reverses (for `cloud` only).
