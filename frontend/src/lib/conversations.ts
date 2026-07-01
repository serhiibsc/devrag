import { API_BASE_URL } from './api'
import type { ConversationMessage, ConversationSummary } from './types'

// Browser-scoped conversation API. Every call carries X-Browser-Id so a browser only ever sees
// (and can delete) the conversations it created. Mirrors the fetch style in lib/admin.ts.
const BASE = `${API_BASE_URL}/api/conversations`

function browserHeaders(browserId: string): HeadersInit {
  return { 'X-Browser-Id': browserId }
}

/** Conversation list for the sidebar, already sorted newest-first by the backend. */
export async function listConversations(browserId: string): Promise<ConversationSummary[]> {
  const res = await fetch(BASE, { headers: browserHeaders(browserId) })
  if (!res.ok) throw new Error(`list failed (${res.status})`)
  return res.json()
}

/** Stored messages for a conversation (assistant turns include persisted citations). [] if not owned (404). */
export async function getConversation(
  browserId: string,
  id: string,
): Promise<ConversationMessage[]> {
  const res = await fetch(`${BASE}/${encodeURIComponent(id)}`, {
    headers: browserHeaders(browserId),
  })
  if (res.status === 404) return []
  if (!res.ok) throw new Error(`view failed (${res.status})`)
  return res.json()
}

/** Permanently delete a conversation (204 on success, 404 if not owned by this browser). */
export async function deleteConversation(browserId: string, id: string): Promise<void> {
  const res = await fetch(`${BASE}/${encodeURIComponent(id)}`, {
    method: 'DELETE',
    headers: browserHeaders(browserId),
  })
  if (!res.ok) throw new Error(`delete failed (${res.status})`)
}
