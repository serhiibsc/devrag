import { API_BASE_URL } from './api'
import type { Citation, QueryRequest, SseEvent } from './types'

/**
 * Streams POST /api/query/stream and invokes onEvent per SSE frame. Uses fetch + ReadableStream
 * (not native EventSource — which is GET-only, header-less, and strips a leading data space that
 * would corrupt whitespace-significant prose deltas; ADR-015 D7.3).
 */
export async function streamQuery(
  req: QueryRequest,
  sessionId: string,
  browserId: string,
  onEvent: (event: SseEvent) => void,
): Promise<void> {
  const response = await fetch(`${API_BASE_URL}/api/query/stream`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Session-Id': sessionId,
      'X-Browser-Id': browserId,
    },
    body: JSON.stringify(req),
  })

  if (!response.ok || !response.body) {
    onEvent({ type: 'error', message: `HTTP ${response.status}` })
    return
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })

    // Frames are separated by a blank line.
    let boundary = buffer.indexOf('\n\n')
    while (boundary >= 0) {
      dispatch(buffer.slice(0, boundary), onEvent)
      buffer = buffer.slice(boundary + 2)
      boundary = buffer.indexOf('\n\n')
    }
  }
  if (buffer.trim().length > 0) {
    dispatch(buffer, onEvent)
  }
}

function dispatch(frame: string, onEvent: (event: SseEvent) => void): void {
  const parsed = parseFrame(frame)
  if (parsed) {
    onEvent(parsed)
  }
}

/**
 * Parses one SSE frame. Spring's SseEmitter writes `event:<name>` and `data:<value>` with NO space
 * after the colon, so we slice exactly past the field name and never trim — prose token whitespace
 * is significant. Multiple data lines join with '\n' (SSE spec).
 */
function parseFrame(frame: string): SseEvent | null {
  let event = 'message'
  const dataLines: string[] = []

  for (const line of frame.split('\n')) {
    if (line.startsWith('event:')) {
      event = line.slice(6).replace(/\r$/, '')
    } else if (line.startsWith('data:')) {
      dataLines.push(line.slice(5))
    }
    // ignore id:, retry:, comments (lines starting with ':'), and blanks
  }

  const data = dataLines.join('\n')
  switch (event) {
    case 'token':
      return { type: 'token', text: data }
    case 'citations':
      return { type: 'citations', citations: safeParseCitations(data) }
    case 'interpreted':
      return { type: 'interpreted', query: data.trim() }
    case 'filter':
      return { type: 'filter', label: data.trim() }
    case 'corpus':
      return { type: 'corpus', corpora: safeParseStringArray(data) }
    case 'warning':
      return { type: 'warning', message: data.trim() }
    case 'error':
      return { type: 'error', message: data.trim() }
    default:
      return null
  }
}

function safeParseCitations(data: string): Citation[] {
  try {
    const parsed = JSON.parse(data)
    return Array.isArray(parsed) ? (parsed as Citation[]) : []
  } catch {
    return []
  }
}

function safeParseStringArray(data: string): string[] {
  try {
    const parsed = JSON.parse(data)
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : []
  } catch {
    return []
  }
}
