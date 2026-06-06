import { API_BASE_URL } from './api'

// Mirrors the backend AdminConversationController.MsgView record.
export interface ConversationMessage {
  role: string
  text: string
}

const ADMIN_BASE = `${API_BASE_URL}/api/admin/conversations`

// Cross-session by design (ADR-016 D8.4): lists every stored conversation id, not just this tab's.
export async function listConversations(): Promise<string[]> {
  const res = await fetch(ADMIN_BASE)
  if (!res.ok) throw new Error(`list failed (${res.status})`)
  return res.json()
}

export async function getConversation(id: string): Promise<ConversationMessage[]> {
  const res = await fetch(`${ADMIN_BASE}/${encodeURIComponent(id)}`)
  if (!res.ok) throw new Error(`view failed (${res.status})`)
  return res.json()
}

export async function deleteConversation(id: string): Promise<void> {
  const res = await fetch(`${ADMIN_BASE}/${encodeURIComponent(id)}`, { method: 'DELETE' })
  if (!res.ok) throw new Error(`delete failed (${res.status})`)
}
