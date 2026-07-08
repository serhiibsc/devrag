import { useCallback, useEffect, useRef, useState } from 'react'
import { getBrowserId } from '../lib/browser'
import {
  deleteConversation,
  getConversation,
  listConversations,
} from '../lib/conversations'
import {
  clearConversationCorpus,
  getConversationCorpus,
  getCurrentConversationId,
  newConversationId,
  setConversationCorpus,
  setCurrentConversationId,
} from '../lib/activeConversation'
import { streamQuery } from '../lib/sseClient'
import type { ConversationMessage, ConversationSummary, Message, SseEvent } from '../lib/types'
import { CorpusSelector } from './CorpusSelector'
import { MessageInput } from './MessageInput'
import { MessageList } from './MessageList'
import { Sidebar } from './Sidebar'

// Map stored conversation turns to render-ready messages (fresh ids; API role is 'user' | other).
function toMessages(stored: ConversationMessage[]): Message[] {
  return stored.map((m) => ({
    id: crypto.randomUUID(),
    role: m.role === 'user' ? 'user' : 'assistant',
    text: m.text,
    citations: m.citations,
  }))
}

// Fold one SSE frame into the streaming assistant message (pure — no React state).
function applyEvent(m: Message, event: SseEvent): Message {
  switch (event.type) {
    case 'token':
      return { ...m, text: m.text + event.text }
    case 'citations':
      return { ...m, citations: event.citations }
    case 'interpreted':
      return { ...m, interpretedAs: event.query }
    case 'filter':
      return { ...m, inferredFilter: event.label }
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

export function Chat() {
  const browserId = useRef(getBrowserId())
  const [conversationId, setConversationId] = useState<string | null>(null)
  const [conversations, setConversations] = useState<ConversationSummary[]>([])
  // Messages are keyed per conversation so an in-flight answer keeps streaming into its own chat
  // even while you view (or start) another one.
  const [messagesByConv, setMessagesByConv] = useState<Record<string, Message[]>>({})
  const [streamingIds, setStreamingIds] = useState<ReadonlySet<string>>(() => new Set())
  const [unread, setUnread] = useState<string[]>([])
  const [corpus, setCorpus] = useState('auto')

  // The active conversation as a ref, so a background stream's completion can tell whether the user
  // is still watching it (else flag its chat unread) without a stale closure.
  const activeIdRef = useRef<string | null>(null)
  useEffect(() => {
    activeIdRef.current = conversationId
  }, [conversationId])

  const streamingIdsRef = useRef<ReadonlySet<string>>(streamingIds)
  useEffect(() => {
    streamingIdsRef.current = streamingIds
  }, [streamingIds])

  const messages = conversationId ? (messagesByConv[conversationId] ?? []) : []
  // Streaming is per-conversation: several chats can stream at once, and the composer is disabled
  // only for the chat you're viewing while ITS own answer streams.
  const currentStreaming = conversationId !== null && streamingIds.has(conversationId)
  const activeTitle = conversations.find((c) => c.id === conversationId)?.title ?? 'New chat'

  const refreshConversations = useCallback(async () => {
    try {
      const list = await listConversations(browserId.current)
      setConversations((prev) => {
        // Keep still-streaming conversations visible even if the backend hasn't listed them yet.
        const listedIds = new Set(list.map((l) => l.id))
        const stillStreaming = prev.filter(
          (c) => streamingIdsRef.current.has(c.id) && !listedIds.has(c.id),
        )
        return stillStreaming.length > 0 ? [...stillStreaming, ...list] : list
      })
    } catch {
      // Non-fatal: the list is a convenience view; keep the last good one on a transient failure.
    }
  }, [])

  // On mount: restore the current conversation, fetch the list, and replay its messages.
  // setState only in promise continuations (per react-hooks/set-state-in-effect).
  useEffect(() => {
    let active = true
    const id = getCurrentConversationId()
    if (id) {
      setConversationId(id)
      setCurrentConversationId(id)
      setCorpus(getConversationCorpus(id) ?? 'auto')
      getConversation(browserId.current, id)
        .then((stored) => active && setMessagesByConv((prev) => ({ ...prev, [id]: toMessages(stored) })))
        .catch(() => active && setMessagesByConv((prev) => ({ ...prev, [id]: [] })))
    }
    listConversations(browserId.current)
      .then((list) => active && setConversations(list))
      .catch(() => undefined)
    return () => {
      active = false
    }
  }, [])

  function patchAssistant(convId: string, assistantId: string, update: (m: Message) => Message) {
    setMessagesByConv((prev) => ({
      ...prev,
      [convId]: (prev[convId] ?? []).map((m) => (m.id === assistantId ? update(m) : m)),
    }))
  }

  function handleNewChat() {
    const id = newConversationId()
    setCurrentConversationId(id)
    setConversationId(id)
    setCorpus('auto')
    setMessagesByConv((prev) => ({ ...prev, [id]: [] }))
  }

  async function handleSelect(id: string) {
    if (id === conversationId) return
    setCurrentConversationId(id)
    setConversationId(id)
    setCorpus(getConversationCorpus(id) ?? 'auto')
    setUnread((prev) => prev.filter((u) => u !== id))
    // Keep the in-session copy — it carries the "Interpreted as" / "Filtered to" chips and any live
    // stream; only fetch a conversation we haven't loaded this session.
    if (messagesByConv[id] !== undefined) return
    try {
      const stored = await getConversation(browserId.current, id)
      setMessagesByConv((prev) => ({ ...prev, [id]: toMessages(stored) }))
    } catch {
      setMessagesByConv((prev) => ({ ...prev, [id]: [] }))
    }
  }

  async function handleDelete(id: string) {
    if (streamingIds.has(id)) return // can't delete a conversation while its answer streams
    if (
      !globalThis.confirm('Delete this conversation? This permanently removes its stored messages.')
    ) {
      return
    }
    try {
      await deleteConversation(browserId.current, id)
    } catch {
      // Refresh below will reconcile with the server even if the delete races.
    }
    clearConversationCorpus(id)
    setMessagesByConv((prev) => {
      const next = { ...prev }
      delete next[id]
      return next
    })
    setUnread((prev) => prev.filter((u) => u !== id))
    if (id === conversationId) {
      const fresh = newConversationId()
      setCurrentConversationId(fresh)
      setConversationId(fresh)
      setCorpus('auto')
      setMessagesByConv((prev) => ({ ...prev, [fresh]: [] }))
    }
    await refreshConversations()
  }

  async function handleSend(text: string) {
    // Block a second send only in the SAME chat; other conversations can stream in parallel.
    if (conversationId !== null && streamingIds.has(conversationId)) return

    // Ensure a conversation id exists (mint + persist on the very first message / after delete).
    let convId = conversationId
    if (!convId) {
      convId = newConversationId()
      setCurrentConversationId(convId)
      setConversationId(convId)
    }
    const target = convId
    // Pin this conversation's corpus (locked once it has messages) so reopening restores it.
    setConversationCorpus(target, corpus)

    const userMessage: Message = { id: crypto.randomUUID(), role: 'user', text }
    const assistantId = crypto.randomUUID()
    setMessagesByConv((prev) => ({
      ...prev,
      [target]: [...(prev[target] ?? []), userMessage, { id: assistantId, role: 'assistant', text: '' }],
    }))
    // Show the chat in the sidebar immediately (with the streaming spinner), not only after the
    // backend lists it post-answer.
    setConversations((prev) =>
      prev.some((c) => c.id === target)
        ? prev
        : [{ id: target, title: null, updatedAt: Date.now() }, ...prev],
    )
    setStreamingIds((prev) => new Set(prev).add(target))

    try {
      await streamQuery({ query: text, corpus }, target, browserId.current, (event) => {
        patchAssistant(target, assistantId, (m) => applyEvent(m, event))
      })
    } catch (e) {
      patchAssistant(target, assistantId, (m) => ({
        ...m,
        warnings: [...(m.warnings ?? []), `error: ${String(e)}`],
      }))
    } finally {
      setStreamingIds((prev) => {
        const next = new Set(prev)
        next.delete(target)
        return next
      })
      // If the user navigated away while this streamed, flag the finished answer on its chat.
      if (target !== activeIdRef.current) {
        setUnread((prev) => (prev.includes(target) ? prev : [...prev, target]))
      }
      // Refresh now, then again to catch the async (~1s) Haiku-generated title for new conversations.
      void refreshConversations()
      setTimeout(() => void refreshConversations(), 1500)
    }
  }

  return (
    <div
      data-corpus={corpus}
      className="flex h-screen bg-gradient-to-b from-slate-50 to-slate-100 text-slate-900"
    >
      <Sidebar
        conversations={conversations}
        activeId={conversationId}
        streamingIds={streamingIds}
        unread={unread}
        onSelect={(id) => void handleSelect(id)}
        onDelete={(id) => void handleDelete(id)}
        onNewChat={handleNewChat}
      />

      <div className="flex h-screen min-w-0 flex-1 flex-col">
        {/* The chat title floats in a pill (mirrors the composer card below) — no full-width
            border, so nothing has to line up with the sidebar header's divider. */}
        <header className="px-6 pb-1 pt-4">
          <div className="mx-auto flex w-full min-w-0 max-w-3xl justify-center">
            <h1 className="max-w-full truncate rounded-full border border-slate-200 bg-white px-4 py-1.5 text-sm font-semibold text-slate-800 shadow-sm">
              {activeTitle}
            </h1>
          </div>
        </header>

        {/* The scroll container spans the full column width so the scrollbar sits at the screen
            edge; the inner div re-centers the content column. */}
        <main className="flex-1 overflow-y-auto px-6 py-6">
          <div className="mx-auto flex min-h-full w-full max-w-3xl flex-col">
            <MessageList
              messages={messages}
              streaming={currentStreaming}
              corpus={corpus}
              onExample={(q) => void handleSend(q)}
            />
          </div>
        </main>

        <footer className="px-6 pb-4 pt-2">
          <div className="mx-auto w-full max-w-3xl">
            <div className="rounded-2xl border border-slate-300 bg-white p-3 shadow-sm transition focus-within:border-[var(--accent)] focus-within:ring-2 focus-within:ring-[var(--accent-soft)]">
            <CorpusSelector
              corpus={corpus}
              onCorpusChange={setCorpus}
              disabled={currentStreaming}
              locked={messages.length > 0}
            />
            <MessageInput disabled={currentStreaming} corpus={corpus} onSend={handleSend} />
            </div>
            {/* Notes sit below the composer card: dark text at a light weight for contrast
                against the grey page gradient. */}
            <div className="mt-2 space-y-0.5">
              <p className="text-center text-[11px] font-light text-slate-900">
                DevRAG answers only from its indexed corpora — always check the cited sources.
              </p>
              <p className="text-center text-[11px] font-light text-slate-900">
              Shakespeare texts from the{' '}
              <a
                className="underline hover:text-slate-600"
                href="https://www.folgerdigitaltexts.org/"
                target="_blank"
                rel="noreferrer"
              >
                Folger Shakespeare
              </a>
              , ©&nbsp;Folger Shakespeare Library, licensed{' '}
              <a
                className="underline hover:text-slate-600"
                href="https://creativecommons.org/licenses/by-nc/3.0/"
                target="_blank"
                rel="noreferrer"
              >
                CC&nbsp;BY-NC&nbsp;3.0
              </a>.
              </p>
            </div>
          </div>
        </footer>
      </div>
    </div>
  )
}
