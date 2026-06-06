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

// Parsed SSE frames from the streaming endpoint (ADR-015 D7.2 → c.2).
export type SseEvent =
  | { type: 'token'; text: string }
  | { type: 'citations'; citations: Citation[] }
  | { type: 'warning'; message: string }
  | { type: 'error'; message: string }
