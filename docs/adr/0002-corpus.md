# ADR-002 — Corpus: Quarkus AsciiDoc from quarkusio/quarkus

**Status:** Accepted

## Context

Need a non-trivial, publicly available documentation corpus that demonstrates real-world ingestion competency beyond the typical Markdown example.

## Decision

Use the official Quarkus documentation in AsciiDoc format, sourced via shallow git clone of `docs/src/main/asciidoc/` from the `quarkusio/quarkus` repository on GitHub, pinned to tag **`3.36.0`** (latest stable as of 2026-05-25; `io.quarkus:quarkus-bom:3.36.0`).

The ref is externalised as `quarkus.docs.ref` in `application.yml` so it can be overridden without code changes. Every ingested chunk carries the ref as metadata (`quarkus_version`), making citations version-aware.

Parse with **asciidoctorj** (JVM port of Asciidoctor), traversing the AST rather than using regex. Resolve `include::` directives during ingestion; skip unresolved includes gracefully.

## Consequences

- Pinned tag makes the demo fully reproducible; citations can state "Quarkus 3.36.0" rather than "main".
- AsciiDoc macros (`include::`, `xref::`, `ifdef::`) require AST traversal — more complex than Markdown parsing but correct.
- Shallow clone (`--depth 1 --branch 3.36.0`) keeps ingestion fast (~100 MB vs multiple GB for full repo history).
- Quarkus docs are comprehensive (~1,000+ pages) — provides a meaningful corpus for retrieval quality evaluation.
- Non-Markdown format is a deliberate differentiator for interview purposes.
- To re-ingest against a newer Quarkus release: update `quarkus.docs.ref`, drop and recreate the Qdrant collection, re-run ingestion.
