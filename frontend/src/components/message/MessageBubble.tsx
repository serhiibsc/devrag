import { renumberCitations } from '../../lib/citations'
import { buildCopyMarkdown } from '../../lib/copyMarkdown'
import type { Message } from '../../lib/types'
import { CitationsFooter } from '../CitationsFooter'
import { CopyButton } from './CopyButton'
import { FilterChip } from './FilterChip'
import { InterpretedChip } from './InterpretedChip'
import { MessageContent } from './MessageContent'

const USER_BUBBLE =
  'max-w-[82%] rounded-2xl rounded-br-sm bg-[var(--accent)] px-4 py-2.5 text-white shadow-sm'
const ASSISTANT_BUBBLE =
  'group max-w-[82%] rounded-2xl rounded-bl-sm bg-white px-4 py-3 text-slate-900 shadow-sm ring-1 ring-slate-200'

export function MessageBubble({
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
    <div className={isAssistant ? 'flex animate-msg-in justify-start' : 'flex animate-msg-in justify-end'}>
      <div className={isAssistant ? ASSISTANT_BUBBLE : USER_BUBBLE}>
        {isAssistant && message.interpretedAs && <InterpretedChip text={message.interpretedAs} />}
        {isAssistant && message.inferredFilter && <FilterChip label={message.inferredFilter} />}

        <MessageContent message={message} display={display} isStreaming={isStreaming} />

        {message.warnings?.map((w) => (
          <p key={w} className="mt-1.5 text-xs text-amber-600">
            ⚠ {w}
          </p>
        ))}

        {isAssistant && display.citations && (
          <CitationsFooter citations={display.citations} usedCorpora={message.usedCorpora} />
        )}

        {/* Copy sits at the very bottom because it copies EVERYTHING the message shows: the chips
            (preamble), the renumbered answer, and the Sources list. */}
        {isAssistant && message.text && !isStreaming && (
          <div className="mt-2 flex justify-end">
            <CopyButton
              text={buildCopyMarkdown(display.text, display.citations, {
                interpretedAs: message.interpretedAs,
                inferredFilter: message.inferredFilter,
                usedCorpora: message.usedCorpora,
              })}
            />
          </div>
        )}
      </div>
    </div>
  )
}
