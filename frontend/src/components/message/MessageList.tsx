import { useEffect, useRef } from 'react'
import type { Message } from '../../lib/types'
import { EmptyState } from './EmptyState'
import { MessageBubble } from './MessageBubble'

interface Props {
  readonly messages: Message[]
  readonly streaming: boolean
  readonly corpus: string
  readonly onExample: (text: string) => void
}

export function MessageList({ messages, streaming, corpus, onExample }: Props) {
  const endRef = useRef<HTMLDivElement>(null)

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
