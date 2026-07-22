import { useCallback, useEffect, useRef, useState } from 'react'
import {
  clearConversationCorpus,
  getConversationCorpus,
  getCurrentConversationId,
  newConversationId,
  setConversationCorpus,
  setCurrentConversationId,
} from '../lib/activeConversation'
import { getBrowserId } from '../lib/browser'
import { deleteConversation, getConversation, listConversations } from '../lib/conversations'
import { applyEvent, toMessages } from '../lib/messages'
import { streamQuery } from '../lib/sseClient'
import type { ConversationSummary, Message } from '../lib/types'

const DEFAULT_CORPUS = 'auto'
// A new conversation is titled asynchronously (~1s, Haiku), so re-list once more after the answer.
const TITLE_REFRESH_MS = 1500

/**
 * All chat state: the conversation list, per-conversation messages, and which conversations are
 * streaming. Messages are keyed by conversation so several chats can stream at once — the composer
 * only blocks the one you are viewing.
 */
export function useChat() {
  const browserId = useRef(getBrowserId())
  const [conversationId, setConversationId] = useState<string | null>(null)
  const [conversations, setConversations] = useState<ConversationSummary[]>([])
  const [messagesByConv, setMessagesByConv] = useState<Record<string, Message[]>>({})
  const [streamingIds, setStreamingIds] = useState<ReadonlySet<string>>(() => new Set())
  const [unread, setUnread] = useState<string[]>([])
  const [corpus, setCorpus] = useState(DEFAULT_CORPUS)

  // Mirrored as refs so a background stream's completion reads current values, not a stale closure.
  const activeIdRef = useRef<string | null>(null)
  useEffect(() => {
    activeIdRef.current = conversationId
  }, [conversationId])

  const streamingIdsRef = useRef<ReadonlySet<string>>(streamingIds)
  useEffect(() => {
    streamingIdsRef.current = streamingIds
  }, [streamingIds])

  const messages = conversationId ? (messagesByConv[conversationId] ?? []) : []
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
      setCorpus(getConversationCorpus(id) ?? DEFAULT_CORPUS)
      getConversation(browserId.current, id)
        .then(
          (stored) =>
            active && setMessagesByConv((prev) => ({ ...prev, [id]: toMessages(stored) })),
        )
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

  function startNewChat() {
    const id = newConversationId()
    setCurrentConversationId(id)
    setConversationId(id)
    setCorpus(DEFAULT_CORPUS)
    setMessagesByConv((prev) => ({ ...prev, [id]: [] }))
  }

  async function selectConversation(id: string) {
    if (id === conversationId) return
    setCurrentConversationId(id)
    setConversationId(id)
    setCorpus(getConversationCorpus(id) ?? DEFAULT_CORPUS)
    setUnread((prev) => prev.filter((u) => u !== id))
    // Keep the in-session copy — it carries the chips and any live stream; only fetch a
    // conversation we haven't loaded this session.
    if (messagesByConv[id] !== undefined) return
    try {
      const stored = await getConversation(browserId.current, id)
      setMessagesByConv((prev) => ({ ...prev, [id]: toMessages(stored) }))
    } catch {
      setMessagesByConv((prev) => ({ ...prev, [id]: [] }))
    }
  }

  async function removeConversation(id: string) {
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
      setCorpus(DEFAULT_CORPUS)
      setMessagesByConv((prev) => ({ ...prev, [fresh]: [] }))
    }
    await refreshConversations()
  }

  async function send(text: string) {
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
      [target]: [
        ...(prev[target] ?? []),
        userMessage,
        { id: assistantId, role: 'assistant', text: '' },
      ],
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
      void refreshConversations()
      setTimeout(() => void refreshConversations(), TITLE_REFRESH_MS)
    }
  }

  return {
    conversationId,
    conversations,
    messages,
    streamingIds,
    unread,
    corpus,
    setCorpus,
    currentStreaming,
    activeTitle,
    send,
    startNewChat,
    selectConversation,
    removeConversation,
  }
}
