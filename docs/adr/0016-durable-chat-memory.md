# ADR-016 — Durable chat memory (Redis) + tracking/admin surface (Day 8)

**Status:** Accepted
**Date:** Day 8

## Context
ADR-004 placed conversational memory (REST stateful and opt-in, MCP stateless); ADR-015
D7.7 wired it with `InMemoryChatMemoryRepository` + `MessageWindowChatMemory`, explicitly
process-local and ephemeral — "Cloud Run scale-to-zero loses memory by design." That was
acceptable for a single-user demo but means a conversation evaporates on every cold start.

Day 8 makes the **cloud** profile's memory durable while keeping local development
dependency-free, and adds a scoped operator surface to inspect and delete stored
conversations. The memory placement (REST opt-in via `X-Session-Id`, MCP always stateless),
the window cap, and the per-call advisor wiring (order `-50`) all carry over from ADR-004 /
ADR-015 unchanged — only the repository implementation and the new admin surface are added.

## Decision

### D8.1 — Dual eviction: count cap + time cap, both apply
`MessageWindowChatMemory(maxMessages = app.chat.memory.window)` keeps the **count cap** from
ADR-015 D7.7 (default 20, `@Min(1) @Max(100)`). Redis adds a **time cap** via
`spring.ai.chat.memory.repository.redis.time-to-live`. The two apply independently and answer
different questions: the window bounds how much history feeds the LLM per call (a
relevance / token-budget control); the TTL bounds how long an idle conversation survives in
the store (a storage-hygiene / privacy control). Conflating them into one knob would force a
single number to mean both "context size" and "retention" — they are not the same concern.

### D8.2 — Redis only in `cloud`; `local` stays in-memory
The `ChatMemoryRepository` bean is **profile-gated**. The `cloud` profile binds
`RedisChatMemoryRepository`; the `local` profile keeps `InMemoryChatMemoryRepository`
(ADR-015 D7.7). Everything else — `MessageWindowChatMemory`, the per-call
`MessageChatMemoryAdvisor` (order `-50`, opt-in on a non-blank `X-Session-Id`, never a default
advisor) — is unchanged, because it depends only on the `ChatMemoryRepository` interface. The
implementation swaps behind that seam; the inner loop needs no Redis container.

### D8.3 — Artifact + configuration (version flagged)
`spring-ai-starter-model-chat-memory-repository-redis` provides the auto-configured
`RedisChatMemoryRepository`, bound from `spring.ai.chat.memory.repository.redis.*`
(connection + `time-to-live`). The version is **BOM-managed** by `spring-ai-bom` — the project
pins `spring-ai = 2.0.0-M8` (`gradle/libs.versions.toml`), so this starter rides the same
`M8 → GA` train with no separate pin.

> **FLAG (drift watch, as of 2026-06-05).** No version drift today — the starter inherits the
> 2.0.0-M8 BOM and will inherit GA on the Day-7/8-boundary bump. Caveat for that bump:
> Spring AI's `M`-series has churned artifact coordinates and config prefixes more than once.
> At the GA bump, confirm against the release notes that (a) the artifact id
> `spring-ai-starter-model-chat-memory-repository-redis` still exists, and (b) the property
> prefix is still `spring.ai.chat.memory.repository.redis` (incl. `time-to-live`). Adjust if
> renamed; do not assume continuity across the GA boundary.

### D8.4 — Tracking / admin surface over the repository
A small read/delete operator surface over the `ChatMemoryRepository`:
- **list** conversation ids (`ChatMemoryRepository.findConversationIds()`),
- **view** one conversation's messages (`findByConversationId`),
- **delete** a conversation (`deleteByConversationId`).

Exposed as a small set of admin REST endpoints plus a small React panel. This **deliberately
pierces** ADR-004's "memory is opaque per-session." That invariant constrains the
*conversational* path — one session cannot read another's history through the chat API. The
admin surface is an explicit, out-of-band **operator** view: scoped, acknowledged, and not
part of the chat contract. It is documented as a tension, not an oversight.

### D8.5 — TestContainers-Redis test for the repository
The repository contract is verified against a real Redis via TestContainers: round-trip
`add → findByConversationId`, window + TTL eviction behaviour, and `deleteByConversationId`.
Cloud Redis **provisioning** (Memorystore + VPC connector) is Day 11 (ADR-006 Day 7→8
amendment), not Day 8 — Day 8 proves the repo against a container, deploy wires the managed
instance.

## Alternatives considered
- **JDBC / Postgres `ChatMemoryRepository`** — reject for now. Redis fits TTL-evicting,
  ephemeral conversation memory natively (no schema migration, native expiry). Revisit only if
  memory ever needs relational querying / joins.
- **Single eviction (window-only or TTL-only)** — reject. Window-only never frees idle storage;
  TTL-only never bounds per-call token cost. Dual eviction (D8.1) is cheap and covers both.
- **Redis on `local` too** — reject. Adds a mandatory container to the inner loop for no demo
  benefit; `InMemoryChatMemoryRepository` is the correct local default (D8.2).
- **No admin surface (treat memory as fully opaque)** — reject. A scoped operator view to
  inspect/delete stored conversations is worth the acknowledged tension with ADR-004 (D8.4).

## Cross-references
- **ADR-004** — memory placement (REST opt-in, MCP stateless). This ADR makes the cloud store
  durable and adds the admin surface that scopedly pierces "opaque per-session." MCP stays
  stateless (it never supplies a session id), so durability changes nothing for MCP.
- **ADR-006** — deployment topology. Cloud Redis = GCP Memorystore reached via a Serverless VPC
  Access connector, provisioned Day 11; see the **Day 7→8 amendment** there. The
  "scale-to-zero loses memory by design" policy is reversed for the `cloud` profile.
- **ADR-015** — D7.7 memory wiring (`MessageWindowChatMemory`, advisor order `-50`, session
  gating). Unchanged except the repository bean swaps by profile (D8.2).

## Consequences
- **Cloud conversations survive scale-to-zero and restarts** (until the TTL expires). This
  reverses ADR-015's "ephemeral by design" — for the `cloud` profile only.
- **Local dev is unchanged** — no Redis dependency, same in-memory behaviour.
- **New infra + networking** (Memorystore + VPC connector) is deferred to Day 11 and
  cost-controlled (provision for the Loom, delete after — ~$5 for a few days; see ADR-006).
- **The admin surface is a privacy-relevant capability** — it can read and delete any stored
  conversation. Acceptable for a single-user tool; it would need authorization before any
  multi-user exposure.
- **GA-bump risk is bounded but real** — the artifact/property drift watch (D8.3) is the one
  thing to re-verify when Spring AI 2.0 GA lands.
