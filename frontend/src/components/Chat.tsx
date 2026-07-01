import { useCallback, useEffect, useRef, useState } from 'react'
import { getBrowserId } from '../lib/browser'
import {
  deleteConversation,
  getConversation,
  listConversations,
} from '../lib/conversations'
import {
  getCurrentConversationId,
  newConversationId,
  setCurrentConversationId,
} from '../lib/session'
import { streamQuery } from '../lib/sseClient'
import type { ConversationSummary, Message } from '../lib/types'
import { CorpusSelector } from './CorpusSelector'
import { MessageInput } from './MessageInput'
import { MessageList } from './MessageList'
import { Sidebar } from './Sidebar'

export function Chat() {
  const browserId = useRef(getBrowserId())
  const [conversationId, setConversationId] = useState<string | null>(null)
  const [conversations, setConversations] = useState<ConversationSummary[]>([])
  const [messages, setMessages] = useState<Message[]>([])
  const [streaming, setStreaming] = useState(false)
  const [corpus, setCorpus] = useState('quarkus')
  const [character, setCharacter] = useState('')

  const refreshConversations = useCallback(async () => {
    try {
      setConversations(await listConversations(browserId.current))
    } catch {
      // Non-fatal: the list is a convenience view; keep the last good one on a transient failure.
    }
  }, [])

  // On mount: restore (or mint) the current conversation, fetch the list, and replay its messages.
  // setState only in promise continuations (per react-hooks/set-state-in-effect).
  useEffect(() => {
    let active = true
    const id = getCurrentConversationId()
    if (id) {
      setConversationId(id)
      setCurrentConversationId(id)
      getConversation(browserId.current, id)
        .then((stored) => {
          if (!active) return
          setMessages(
            stored.map((m) => ({
              id: crypto.randomUUID(),
              role: m.role === 'user' ? 'user' : 'assistant',
              text: m.text,
              citations: m.citations,
            })),
          )
        })
        .catch(() => active && setMessages([]))
    }
    listConversations(browserId.current)
      .then((list) => active && setConversations(list))
      .catch(() => undefined)
    return () => {
      active = false
    }
  }, [])

  function patchAssistant(id: string, update: (m: Message) => Message) {
    setMessages((prev) => prev.map((m) => (m.id === id ? update(m) : m)))
  }

  function handleNewChat() {
    if (streaming) return
    const id = newConversationId()
    setCurrentConversationId(id)
    setConversationId(id)
    setMessages([])
  }

  async function handleSelect(id: string) {
    if (streaming || id === conversationId) return
    setCurrentConversationId(id)
    setConversationId(id)
    try {
      const stored = await getConversation(browserId.current, id)
      setMessages(
        stored.map((m) => ({
          id: crypto.randomUUID(),
          role: m.role === 'user' ? 'user' : 'assistant',
          text: m.text,
          citations: m.citations,
        })),
      )
    } catch {
      setMessages([])
    }
  }

  async function handleDelete(id: string) {
    if (streaming) return
    if (!window.confirm('Delete this conversation? This permanently removes its stored messages.')) {
      return
    }
    try {
      await deleteConversation(browserId.current, id)
    } catch {
      // Refresh below will reconcile with the server even if the delete races.
    }
    if (id === conversationId) {
      const fresh = newConversationId()
      setCurrentConversationId(fresh)
      setConversationId(fresh)
      setMessages([])
    }
    await refreshConversations()
  }

  // characterOverride lets an example chip apply its speaker filter immediately (state updates are
  // async, so reading `character` here would lag a click that also calls setCharacter).
  async function handleSend(text: string, characterOverride?: string) {
    if (streaming) return

    // Ensure a conversation id exists (mint + persist on the very first message / after delete).
    let convId = conversationId
    if (!convId) {
      convId = newConversationId()
      setCurrentConversationId(convId)
      setConversationId(convId)
    }

    const userMessage: Message = { id: crypto.randomUUID(), role: 'user', text }
    const assistantId = crypto.randomUUID()
    setMessages((prev) => [
      ...prev,
      userMessage,
      { id: assistantId, role: 'assistant', text: '' },
    ])
    setStreaming(true)

    const effectiveCharacter = characterOverride ?? character
    const filter =
      corpus === 'drama' && effectiveCharacter.trim()
        ? { character: effectiveCharacter.trim().toUpperCase() }
        : undefined

    try {
      await streamQuery({ query: text, corpus, filter }, convId, browserId.current, (event) => {
        switch (event.type) {
          case 'token':
            patchAssistant(assistantId, (m) => ({ ...m, text: m.text + event.text }))
            break
          case 'citations':
            patchAssistant(assistantId, (m) => ({ ...m, citations: event.citations }))
            break
          case 'interpreted':
            patchAssistant(assistantId, (m) => ({ ...m, interpretedAs: event.query }))
            break
          case 'warning':
            patchAssistant(assistantId, (m) => ({
              ...m,
              warnings: [...(m.warnings ?? []), event.message],
            }))
            break
          case 'error':
            patchAssistant(assistantId, (m) => ({
              ...m,
              text: m.text || '(no response)',
              warnings: [...(m.warnings ?? []), `error: ${event.message}`],
            }))
            break
        }
      })
    } catch (e) {
      patchAssistant(assistantId, (m) => ({
        ...m,
        warnings: [...(m.warnings ?? []), `error: ${String(e)}`],
      }))
    } finally {
      setStreaming(false)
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
        disabled={streaming}
        onSelect={(id) => void handleSelect(id)}
        onDelete={(id) => void handleDelete(id)}
        onNewChat={handleNewChat}
      />

      <div className="flex h-screen min-w-0 flex-1 flex-col">
        <header className="border-b border-slate-200/70 bg-white/70 px-6 py-3 backdrop-blur">
          <div className="mx-auto flex w-full max-w-3xl items-center gap-3">
            <div>
              <h1 className="text-base font-semibold leading-tight">DevRAG</h1>
              <p className="text-xs text-slate-500">Quarkus docs + Shakespeare drama</p>
            </div>
          </div>
        </header>

        <main className="mx-auto w-full max-w-3xl flex-1 overflow-y-auto px-6 py-6">
          <MessageList
            messages={messages}
            streaming={streaming}
            corpus={corpus}
            onExample={(q, ch) => {
              if (ch !== undefined) setCharacter(ch)
              void handleSend(q, ch)
            }}
          />
        </main>

        <footer className="border-t border-slate-200/70 bg-white/70 px-6 py-4 backdrop-blur">
          <div className="mx-auto w-full max-w-3xl">
            <CorpusSelector
              corpus={corpus}
              onCorpusChange={setCorpus}
              character={character}
              onCharacterChange={setCharacter}
              disabled={streaming}
              locked={messages.length > 0}
            />
            <MessageInput disabled={streaming} corpus={corpus} onSend={handleSend} />
            <p className="mt-2 text-center text-[11px] text-slate-400">
              DevRAG answers only from its indexed corpora — always check the cited sources.
            </p>
            <p className="mt-1 text-center text-[11px] text-slate-400">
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
        </footer>
      </div>
    </div>
  )
}
