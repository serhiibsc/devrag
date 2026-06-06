import { useCallback, useEffect, useState } from 'react'
import {
  deleteConversation,
  getConversation,
  listConversations,
} from '../lib/admin'
import type { ConversationMessage } from '../lib/admin'

/**
 * Out-of-band operator view over stored REST chat memory (ADR-016 D8.4) — the deliberate ADR-004
 * "opaque per-session" piercing. Lives on its own /admin route, never the chat flow. Lists ALL
 * conversation ids (cross-session), so it is intentionally NOT tied to the tab's session id.
 * useState + fetch only, matching the D7.6 UI (no router / state lib).
 */
export function AdminPanel() {
  const [ids, setIds] = useState<string[]>([])
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [messages, setMessages] = useState<ConversationMessage[]>([])
  const [error, setError] = useState<string | null>(null)
  const [loadingIds, setLoadingIds] = useState(true)

  // Reusable reload for the Refresh button + post-delete (event handlers — synchronous setState
  // is fine outside an effect).
  const refreshIds = useCallback(async () => {
    setLoadingIds(true)
    setError(null)
    try {
      setIds(await listConversations())
    } catch (e) {
      setError(String(e))
    } finally {
      setLoadingIds(false)
    }
  }, [])

  // Initial load: setState only in the promise continuations (not synchronously in the effect
  // body), per react-hooks/set-state-in-effect.
  useEffect(() => {
    let active = true
    listConversations()
      .then((data) => active && setIds(data))
      .catch((e) => active && setError(String(e)))
      .finally(() => active && setLoadingIds(false))
    return () => {
      active = false
    }
  }, [])

  async function handleSelect(id: string) {
    setSelectedId(id)
    setError(null)
    try {
      setMessages(await getConversation(id))
    } catch (e) {
      setError(String(e))
      setMessages([])
    }
  }

  async function handleDelete(id: string) {
    if (
      !window.confirm(
        `Delete conversation ${id}?\nThis permanently removes all of its stored messages.`,
      )
    ) {
      return
    }
    setError(null)
    try {
      await deleteConversation(id)
      if (selectedId === id) {
        setSelectedId(null)
        setMessages([])
      }
      await refreshIds()
    } catch (e) {
      setError(String(e))
    }
  }

  return (
    <div className="flex h-screen flex-col bg-slate-50 text-slate-900">
      <header className="border-b border-slate-200 px-6 py-4">
        <h1 className="text-xl font-semibold">DevRAG — Conversation Admin</h1>
        <p className="text-sm text-slate-500">
          Operator view over stored REST chat memory · out-of-band · cross-session
        </p>
      </header>
      <main className="mx-auto flex w-full max-w-5xl flex-1 gap-6 overflow-hidden px-6 py-6">
        <aside className="flex w-72 flex-col rounded-lg border border-slate-200 bg-white">
          <div className="flex items-center justify-between border-b border-slate-200 px-4 py-2">
            <span className="text-sm font-medium">Conversations ({ids.length})</span>
            <button
              onClick={() => void refreshIds()}
              className="text-xs text-slate-500 hover:text-slate-900"
            >
              Refresh
            </button>
          </div>
          <ul className="flex-1 overflow-y-auto">
            {loadingIds && (
              <li className="px-4 py-2 text-sm text-slate-400">Loading…</li>
            )}
            {!loadingIds && ids.length === 0 && (
              <li className="px-4 py-2 text-sm text-slate-400">No conversations</li>
            )}
            {ids.map((id) => (
              <li
                key={id}
                className={`flex items-center justify-between gap-2 px-4 py-2 text-sm ${
                  id === selectedId ? 'bg-slate-100' : ''
                }`}
              >
                <button
                  onClick={() => void handleSelect(id)}
                  className="truncate text-left hover:text-slate-900"
                  title={id}
                >
                  {id}
                </button>
                <button
                  onClick={() => void handleDelete(id)}
                  className="shrink-0 text-xs text-red-600 hover:text-red-800"
                >
                  Delete
                </button>
              </li>
            ))}
          </ul>
        </aside>
        <section className="flex-1 overflow-y-auto rounded-lg border border-slate-200 bg-white p-4">
          {error && <p className="mb-3 text-sm text-red-600">{error}</p>}
          {!selectedId && (
            <p className="text-sm text-slate-400">
              Select a conversation to view its messages.
            </p>
          )}
          {selectedId && (
            <>
              <h2 className="mb-3 break-all text-sm font-medium text-slate-700">
                {selectedId}
              </h2>
              {messages.length === 0 ? (
                <p className="text-sm text-slate-400">No messages.</p>
              ) : (
                <ol className="space-y-3">
                  {messages.map((m, i) => (
                    <li key={i} className="rounded border border-slate-100 p-3">
                      <div className="mb-1 text-xs font-semibold uppercase tracking-wide text-slate-400">
                        {m.role}
                      </div>
                      <div className="whitespace-pre-wrap text-sm">{m.text}</div>
                    </li>
                  ))}
                </ol>
              )}
            </>
          )}
        </section>
      </main>
    </div>
  )
}
