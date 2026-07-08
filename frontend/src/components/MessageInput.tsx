import { useState, type KeyboardEvent } from 'react'
import { corpusCopy } from '../lib/corpusCopy'

interface Props {
  readonly disabled: boolean
  readonly corpus: string
  readonly onSend: (text: string) => void
}

export function MessageInput({ disabled, corpus, onSend }: Props) {
  const [value, setValue] = useState('')

  function submit() {
    const text = value.trim()
    if (!text || disabled) {
      return
    }
    onSend(text)
    setValue('')
  }

  function onKeyDown(e: KeyboardEvent<HTMLTextAreaElement>) {
    // Enter sends; Shift+Enter inserts a newline.
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault()
      submit()
    }
  }

  return (
    // Borderless: the composer card in Chat's footer draws the border and focus ring.
    <div className="flex items-end gap-2">
      {/* The textarea stays editable while an answer streams (compose your next question); only
          the send button is blocked until the stream completes. */}
      <textarea
        className="flex-1 resize-none bg-transparent px-2 py-1.5 text-[15px] placeholder:text-slate-400 focus:outline-none"
        rows={2}
        placeholder={corpusCopy(corpus).placeholder}
        value={value}
        onChange={(e) => setValue(e.target.value)}
        onKeyDown={onKeyDown}
      />
      <button
        type="button"
        aria-label="Send"
        className="grid h-9 w-9 shrink-0 place-items-center rounded-xl bg-[var(--accent)] text-white transition hover:bg-[var(--accent-strong)] disabled:cursor-not-allowed disabled:opacity-40"
        disabled={disabled || value.trim().length === 0}
        onClick={submit}
      >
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
          <path d="m5 12 7-7 7 7" />
          <path d="M12 19V5" />
        </svg>
      </button>
    </div>
  )
}
