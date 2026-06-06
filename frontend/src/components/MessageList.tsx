import { useEffect, useRef } from 'react'
import type { Message } from '../lib/types'
import { CitationsFooter } from './CitationsFooter'

export function MessageList({ messages }: { messages: Message[] }) {
  const endRef = useRef<HTMLDivElement>(null)

  // Keep the latest message (and streaming deltas) in view.
  useEffect(() => {
    endRef.current?.scrollIntoView({ behavior: 'smooth' })
  }, [messages])

  if (messages.length === 0) {
    return (
      <div className="flex h-full items-center justify-center text-slate-400">
        Ask a question about Quarkus.
      </div>
    )
  }

  return (
    <div className="space-y-4">
      {messages.map((m) => (
        <div
          key={m.id}
          className={m.role === 'user' ? 'flex justify-end' : 'flex justify-start'}
        >
          <div
            className={
              m.role === 'user'
                ? 'max-w-[80%] rounded-lg bg-blue-600 px-4 py-2 text-white whitespace-pre-wrap'
                : 'max-w-[80%] rounded-lg bg-white px-4 py-2 text-slate-900 shadow-sm ring-1 ring-slate-200'
            }
          >
            <div className="whitespace-pre-wrap">
              {m.text || (m.role === 'assistant' ? '…' : '')}
            </div>
            {m.warnings?.map((w) => (
              <p key={w} className="mt-1 text-xs text-amber-600">
                ⚠ {w}
              </p>
            ))}
            {m.role === 'assistant' && m.citations && (
              <CitationsFooter citations={m.citations} />
            )}
          </div>
        </div>
      ))}
      <div ref={endRef} />
    </div>
  )
}
