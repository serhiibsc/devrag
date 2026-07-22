import type { ConversationMessage, Message, SseEvent } from './types'

/** Map stored conversation turns to render-ready messages (fresh ids; API role is 'user' | other). */
export function toMessages(stored: ConversationMessage[]): Message[] {
  return stored.map((m) => ({
    id: crypto.randomUUID(),
    role: m.role === 'user' ? 'user' : 'assistant',
    text: m.text,
    citations: m.citations,
  }))
}

/** Fold one SSE frame into the streaming assistant message. Pure — no React state. */
export function applyEvent(m: Message, event: SseEvent): Message {
  switch (event.type) {
    case 'token':
      return { ...m, text: m.text + event.text }
    case 'citations':
      return { ...m, citations: event.citations }
    case 'interpreted':
      return { ...m, interpretedAs: event.query }
    case 'filter':
      return { ...m, inferredFilter: event.label }
    case 'corpus':
      return { ...m, usedCorpora: event.corpora }
    case 'warning':
      return { ...m, warnings: [...(m.warnings ?? []), event.message] }
    case 'error':
      return {
        ...m,
        text: m.text || '(no response)',
        warnings: [...(m.warnings ?? []), `error: ${event.message}`],
      }
  }
}
