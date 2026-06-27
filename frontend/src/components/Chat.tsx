import { useRef, useState } from 'react'
import { getSessionId } from '../lib/session'
import { streamQuery } from '../lib/sseClient'
import type { Message } from '../lib/types'
import { MessageInput } from './MessageInput'
import { MessageList } from './MessageList'

export function Chat() {
  const [messages, setMessages] = useState<Message[]>([])
  const [streaming, setStreaming] = useState(false)
  const sessionId = useRef(getSessionId())

  function patchAssistant(id: string, update: (m: Message) => Message) {
    setMessages((prev) => prev.map((m) => (m.id === id ? update(m) : m)))
  }

  async function handleSend(text: string) {
    if (streaming) {
      return
    }
    const userMessage: Message = { id: crypto.randomUUID(), role: 'user', text }
    const assistantId = crypto.randomUUID()
    setMessages((prev) => [
      ...prev,
      userMessage,
      { id: assistantId, role: 'assistant', text: '' },
    ])
    setStreaming(true)

    try {
      await streamQuery({ query: text }, sessionId.current, (event) => {
        switch (event.type) {
          case 'token':
            patchAssistant(assistantId, (m) => ({ ...m, text: m.text + event.text }))
            break
          case 'citations':
            patchAssistant(assistantId, (m) => ({ ...m, citations: event.citations }))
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
    }
  }

  return (
    <div className="flex h-screen flex-col bg-gradient-to-b from-slate-50 to-slate-100 text-slate-900">
      <header className="border-b border-slate-200/70 bg-white/70 px-6 py-3 backdrop-blur">
        <div className="mx-auto flex w-full max-w-3xl items-center gap-3">
          <div className="grid h-9 w-9 place-items-center rounded-xl bg-gradient-to-br from-indigo-500 to-violet-600 text-white shadow-sm">
            <svg
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              strokeLinecap="round"
              strokeLinejoin="round"
              className="h-5 w-5"
              aria-hidden="true"
            >
              <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" />
              <path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" />
            </svg>
          </div>
          <div>
            <h1 className="text-base font-semibold leading-tight">DevRAG</h1>
            <p className="text-xs text-slate-500">Quarkus documentation assistant</p>
          </div>
        </div>
      </header>

      <main className="mx-auto w-full max-w-3xl flex-1 overflow-y-auto px-6 py-6">
        <MessageList messages={messages} streaming={streaming} onExample={handleSend} />
      </main>

      <footer className="border-t border-slate-200/70 bg-white/70 px-6 py-4 backdrop-blur">
        <div className="mx-auto w-full max-w-3xl">
          <MessageInput disabled={streaming} onSend={handleSend} />
          <p className="mt-2 text-center text-[11px] text-slate-400">
            DevRAG answers only from the Quarkus docs — always check the cited sources.
          </p>
        </div>
      </footer>
    </div>
  )
}
