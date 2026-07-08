import { useEffect, useRef, useState } from 'react'
import { renumberCitations } from '../lib/citations'
import { corpusCopy } from '../lib/corpusCopy'
import type { Message } from '../lib/types'
import { CitationsFooter } from './CitationsFooter'
import { Markdown } from './Markdown'

interface Props {
  readonly messages: Message[]
  readonly streaming: boolean
  readonly corpus: string
  readonly onExample: (text: string) => void
}

export function MessageList({ messages, streaming, corpus, onExample }: Props) {
  const endRef = useRef<HTMLDivElement>(null)

  // Keep the latest message (and streaming deltas) in view.
  useEffect(() => {
    endRef.current?.scrollIntoView({ behavior: 'smooth' })
  }, [messages])

  if (messages.length === 0) {
    return <EmptyState corpus={corpus} onExample={onExample} />
  }

  return (
    <div className="space-y-5">
      {messages.map((m, i) => (
        <MessageBubble
          key={m.id}
          message={m}
          isStreaming={streaming && i === messages.length - 1 && m.role === 'assistant'}
        />
      ))}
      <div ref={endRef} />
    </div>
  )
}

function MessageBubble({
  message,
  isStreaming,
}: {
  readonly message: Message
  readonly isStreaming: boolean
}) {
  const isAssistant = message.role === 'assistant'
  // Once the answer is complete and its citations are in, renumber them 1..N by order of appearance
  // (and rewrite the inline [n] markers to match). Left raw while streaming.
  const display =
    isAssistant && message.citations && !isStreaming
      ? renumberCitations(message.text, message.citations)
      : { text: message.text, citations: message.citations }

  return (
    <div
      className={
        message.role === 'user'
          ? 'flex animate-msg-in justify-end'
          : 'flex animate-msg-in justify-start'
      }
    >
      <div
        className={
          message.role === 'user'
            ? 'max-w-[82%] rounded-2xl rounded-br-sm bg-[var(--accent)] px-4 py-2.5 text-white shadow-sm'
            : 'group max-w-[82%] rounded-2xl rounded-bl-sm bg-white px-4 py-3 text-slate-900 shadow-sm ring-1 ring-slate-200'
        }
      >
        {isAssistant && message.interpretedAs && <InterpretedChip text={message.interpretedAs} />}
        {isAssistant && message.inferredFilter && <FilterChip label={message.inferredFilter} />}

        <MessageContent message={message} display={display} isStreaming={isStreaming} />

        {message.warnings?.map((w) => (
          <p key={w} className="mt-1.5 text-xs text-amber-600">
            ⚠ {w}
          </p>
        ))}

        {isAssistant && message.text && !isStreaming && (
          <div className="mt-1.5 flex">
            <CopyButton text={message.text} />
          </div>
        )}

        {isAssistant && display.citations && <CitationsFooter citations={display.citations} />}
      </div>
    </div>
  )
}

function MessageContent({
  message,
  display,
  isStreaming,
}: {
  readonly message: Message
  readonly display: { text: string; citations: Message['citations'] }
  readonly isStreaming: boolean
}) {
  if (!message.text && isStreaming) {
    return (
      <output className="block text-sm font-medium">
        <span className="animate-shimmer-text">Searching the corpus…</span>
      </output>
    )
  }
  if (message.role === 'assistant') {
    return (
      <div>
        <Markdown>{display.text || '…'}</Markdown>
        {isStreaming && (
          <span className="animate-caret ml-0.5 inline-block h-4 w-[3px] translate-y-0.5 rounded-sm bg-[var(--accent)] align-middle" />
        )}
      </div>
    )
  }
  return <div className="text-[15px] leading-relaxed whitespace-pre-wrap">{message.text}</div>
}

function InterpretedChip({ text }: { readonly text: string }) {
  return (
    <div className="mb-2 flex items-start gap-1.5 text-[12px] leading-snug text-slate-500">
      <svg
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
        className="mt-0.5 h-3.5 w-3.5 flex-none text-[var(--accent)]"
        aria-hidden="true"
      >
        <path d="M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8" />
        <path d="M3 3v5h5" />
        <path d="M12 7v5l4 2" />
      </svg>
      <span>
        Interpreted as <span className="font-medium text-slate-700">“{text}”</span>
      </span>
    </div>
  )
}

function FilterChip({ label }: { readonly label: string }) {
  return (
    <div className="mb-2 flex items-start gap-1.5 text-[12px] leading-snug text-slate-500">
      <svg
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
        className="mt-0.5 h-3.5 w-3.5 flex-none text-[var(--accent)]"
        aria-hidden="true"
      >
        <path d="M22 3H2l8 9.46V19l4 2v-8.54L22 3z" />
      </svg>
      <span>
        Filtered to <span className="font-medium text-slate-700">{label}</span>
      </span>
    </div>
  )
}

function EmptyState({
  corpus,
  onExample,
}: {
  readonly corpus: string
  readonly onExample: (text: string) => void
}) {
  const copy = corpusCopy(corpus)
  return (
    // flex-1: fills the min-h-full column that Chat's scroll container provides.
    <div className="flex flex-1 flex-col items-center justify-center text-center">
      <div className="mb-4 grid h-12 w-12 place-items-center rounded-2xl bg-gradient-to-br from-[var(--accent-from)] to-[var(--accent-to)] text-white shadow">
        <svg
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="2"
          strokeLinecap="round"
          strokeLinejoin="round"
          className="h-6 w-6"
          aria-hidden="true"
        >
          <path d="m21 21-4.3-4.3" />
          <circle cx="11" cy="11" r="8" />
        </svg>
      </div>
      <h2 className="text-lg font-semibold text-slate-800">{copy.title}</h2>
      <p className="mt-1 max-w-sm text-sm text-slate-500">{copy.subtitle}</p>
      <div className="mt-5 flex flex-wrap justify-center gap-2">
        {copy.examples.map((ex) => (
          <button
            key={ex.q}
            type="button"
            onClick={() => onExample(ex.q)}
            className="rounded-full border border-slate-200 bg-white px-3.5 py-1.5 text-sm text-slate-600 shadow-sm transition hover:border-[var(--accent)] hover:text-[var(--accent)]"
          >
            {ex.q}
          </button>
        ))}
      </div>
    </div>
  )
}

function CopyButton({ text }: { readonly text: string }) {
  const [copied, setCopied] = useState(false)
  return (
    <button
      type="button"
      onClick={() => {
        void navigator.clipboard.writeText(text)
        setCopied(true)
        setTimeout(() => setCopied(false), 1500)
      }}
      className="rounded-md px-1.5 py-0.5 text-[11px] font-medium text-slate-400 opacity-0 transition hover:bg-slate-100 hover:text-slate-600 group-hover:opacity-100"
    >
      {copied ? 'Copied ✓' : 'Copy'}
    </button>
  )
}
