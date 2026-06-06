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
    <div className="flex h-screen flex-col bg-slate-50 text-slate-900">
      <header className="border-b border-slate-200 px-6 py-4">
        <h1 className="text-xl font-semibold">DevRAG</h1>
        <p className="text-sm text-slate-500">Quarkus documentation assistant</p>
      </header>
      <main className="mx-auto w-full max-w-3xl flex-1 overflow-y-auto px-6 py-6">
        <MessageList messages={messages} />
      </main>
      <footer className="border-t border-slate-200 bg-white px-6 py-4">
        <div className="mx-auto w-full max-w-3xl">
          <MessageInput disabled={streaming} onSend={handleSend} />
        </div>
      </footer>
    </div>
  )
}
