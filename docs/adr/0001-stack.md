# ADR-001 — Stack: Spring Boot 4 + Spring AI 2.0 + Java 25 + Modulith

**Status:** Accepted

## Context

Need a modern Java stack that supports Spring AI 2.x (which requires Spring Boot 4), has long-term Java support, and enforces module boundaries to demonstrate architectural discipline in interview settings.

## Decision

- **Spring Boot 4.0** (Spring Framework 7) — Spring AI 2.x is Boot-4-only; Boot 3.5 is capped at Spring AI 1.x.
- **Spring AI 2.0.0-M7** — latest milestone before GA (2026-05-28); upgrade planned around day 4-5.
- **Java 25 LTS** — sits inside Boot 4's Java 17–26 support window; virtual threads are first-class citizens (no preview flag).
- **Spring Modulith** — enforces hard module boundaries via `@ModuleTest`; prevents architectural drift during fast iteration.
- **Servlet stack / Spring MVC** — no WebFlux; simpler model, virtual threads provide the concurrency.

## Consequences

- Spring AI 2.0 API may shift slightly at GA — budget one refactor session (~2 h) around day 4-5.
- Spring Boot 4 is very new; fewer Stack Overflow answers available.
- Virtual threads remove need for reactive programming while keeping high concurrency.
