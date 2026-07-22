import type { Message } from '../../lib/types'
import { Markdown } from '../Markdown'

export function MessageContent({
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
