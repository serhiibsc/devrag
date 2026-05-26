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
