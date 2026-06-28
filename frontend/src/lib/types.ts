// Mirrors the backend com.devrag.common.Citation record.
export interface Citation {
  id: number
  title: string
  section?: string
  url: string
  snippet: string
  score: number
}

export interface Message {
  id: string
  role: 'user' | 'assistant'
  text: string
  citations?: Citation[]
  warnings?: string[]
}

// Request body for POST /api/query/stream (sessionId travels in the X-Session-Id header).
export interface QueryRequest {
  query: string
  topK?: number
}

// One row in the sidebar conversation list (GET /api/conversations). title is null for ~1s after
// the first message until the backend generates it asynchronously (Haiku).
export interface ConversationSummary {
  id: string
  title: string | null
  updatedAt: number
}

// One stored message replayed when reopening a conversation (GET /api/conversations/{id}).
// Citations are live-only, so reopened assistant messages carry text only.
export interface ConversationMessage {
  role: string
  text: string
}

// Parsed SSE frames from the streaming endpoint (ADR-015 D7.2 → c.2).
export type SseEvent =
  | { type: 'token'; text: string }
  | { type: 'citations'; citations: Citation[] }
  | { type: 'warning'; message: string }
  | { type: 'error'; message: string }
