# Stack and Deployment

_Consolidates ADR-001 (stack) + ADR-006 (deployment-topology)._

## ADR-001 — Stack: Spring Boot 4 + Spring AI 2.0 + Java 25 + Modulith

**Status:** Accepted

**Context.** Need a modern Java stack that supports Spring AI 2.x (which requires Spring Boot 4), has long-term Java support, and enforces module boundaries to demonstrate architectural discipline.

**Decision.**
- **Spring Boot 4.0** (Spring Framework 7) — Spring AI 2.x is Boot-4-only; Boot 3.5 caps at Spring AI 1.x.
- **Spring AI 2.0.0-M7** — latest milestone before GA (2026-05-28); upgrade planned day 4-5.
- **Java 25 LTS** — inside Boot 4's Java 17–26 support window; virtual threads are first-class (no preview flag).
- **Spring Modulith** — enforces hard module boundaries via `@ModuleTest`; prevents architectural drift during fast iteration.
- **Servlet stack / Spring MVC** — no WebFlux; simpler model, virtual threads provide the concurrency.

**Consequences.**
- Spring AI 2.0 API may shift at GA — budget ~2 h refactor around day 4-5.
- Spring Boot 4 is very new; fewer Stack Overflow answers.
- Virtual threads remove the need for reactive programming while keeping high concurrency.

## ADR-006 — Deployment Topology: Monorepo, Two Cloud Run Services

**Status:** Accepted

**Context.** Two distinct runtime components — a JVM backend (Spring Boot) and a static frontend (React/Vite) — both need to be deployed and publicly accessible.

**Decision.** Monorepo with two Cloud Run services:
- `devrag-api` — JVM image (`eclipse-temurin:25-jre`), built from `backend/Dockerfile`.
- `devrag-ui` — nginx image, built from `frontend/Dockerfile` (day 7).

- **CI/CD:** single GitHub Actions workflow builds both images on push to `main` and deploys with `gcloud run deploy` (run once per service).
- **CORS:** allowed origin for `devrag-api` is injected via `CORS_ALLOWED_ORIGIN` env var — computed post-deploy from the `devrag-ui` Cloud Run URL by a workflow step that patches the API service config.
- **Secrets:** all credentials via `gcloud run deploy --set-secrets` (Secret Manager). No secrets in image or repo.

**Consequences.**
- Two Cloud Run services = two cold-start surfaces; CDS archive in the JVM image mitigates API startup time.
- CORS URL coupling broken by env-driven config — no hardcoded URLs in source.
- Free-tier Cloud Run is sufficient for demo traffic; scale-to-zero by default.
- Frontend is a separate Cloud Run service (standard nginx), not served by Spring Boot — clean separation.

**Day 7→8 amendment — Cloud Run statefulness (ADR-016).** Day 7 (ADR-015 D7.7 / ADR-004) documented chat memory as process-local and ephemeral ("Cloud Run scale-to-zero loses memory by design"). ADR-016 makes the **cloud** profile's chat memory durable (Redis), reversing that policy for cloud only.
- **Statefulness reversal.** Cloud memory now survives scale-to-zero and restarts (until TTL expires). The "lost by design" policy now applies to the `local` profile only.
- **Managed Redis: Redis Cloud free tier.** GCP Memorystore was the original plan but cannot host `RedisChatMemoryRepository` (needs RedisJSON + RediSearch; Memorystore's `FT.*` supports HASH + VECTOR only — see ADR-016's post-acceptance finding). Redis Cloud free tier provides RedisJSON + RediSearch at no cost. No per-hour cost, nothing to tear down after the Loom.
- **Networking: public TLS endpoint — no VPC connector.** Redis Cloud is reached over its public `rediss://` endpoint (TLS + auth), so the Serverless VPC Access connector is dropped. One fewer deploy step and failure surface.
- **Scope otherwise unchanged.** Still two Cloud Run services, Secret Manager for credentials, env-driven CORS. The Redis connection is injected as `REDIS_URL` (a `rediss://` URL) via Secret Manager like every other credential (invariant 4).

**Cross-reference:** ADR-016 (durable chat memory) for the application-side wiring; ADR-004 / ADR-015 for the original ephemeral policy this amendment reverses (cloud only).
