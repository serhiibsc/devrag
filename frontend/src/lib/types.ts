// Mirrors the backend com.devrag.common.Citation record.
export interface Citation {
  id: number
  title: string
  section?: string
  url: string
  // Drama "speech start" link — the Folger per-speech anchor for reading the whole speech in
  // context; absent for Quarkus and when it would duplicate url (the exact-match text fragment).
  // See ADR-0009 D9.5 (the two Folger highlighters can't co-render in one URL → two links).
  contextUrl?: string
  snippet: string
  score: number
  // Folger Through Line Number for drama-corpus citations (the verifiable line id); absent otherwise.
  ftln?: number
}

export interface Message {
  id: string
  role: 'user' | 'assistant'
  text: string
  citations?: Citation[]
  warnings?: string[]
  // The standalone query a multi-turn follow-up was condensed to before retrieval (the
  // "Interpreted as …" chip). Absent when nothing was rewritten (first turn / already standalone).
  interpretedAs?: string
  // A display label for a drama speaker/act/scene filter inferred from the query (e.g. "HAMLET"),
  // shown as a chip. Absent for non-drama or when no speaker was inferred.
  inferredFilter?: string
}

// Drama-corpus metadata filter (mirrors com.devrag.common.DramaFilter). Exact-match keys.
export interface DramaFilter {
  character?: string
  act?: string
  scene?: string
}

// Request body for POST /api/query/stream (sessionId travels in the X-Session-Id header).
// corpus: 'quarkus' (default) | 'drama' | 'auto' (router picks). filter narrows a drama query.
export interface QueryRequest {
  query: string
  topK?: number
  corpus?: string
  filter?: DramaFilter
}

// One row in the sidebar conversation list (GET /api/conversations). title is null for ~1s after
// the first message until the backend generates it asynchronously (Haiku).
export interface ConversationSummary {
  id: string
  title: string | null
  updatedAt: number
}

// One stored message replayed when reopening a conversation (GET /api/conversations/{id}).
// Assistant turns carry their persisted citations (the CITED marker is stripped server-side).
export interface ConversationMessage {
  role: string
  text: string
  citations?: Citation[]
}

// Parsed SSE frames from the streaming endpoint (ADR-015 D7.2 → c.2).
export type SseEvent =
  | { type: 'token'; text: string }
  | { type: 'citations'; citations: Citation[] }
  | { type: 'interpreted'; query: string }
  | { type: 'filter'; label: string }
  | { type: 'warning'; message: string }
  | { type: 'error'; message: string }
