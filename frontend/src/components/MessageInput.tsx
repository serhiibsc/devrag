import { useState, type KeyboardEvent } from 'react'

interface Props {
  readonly disabled: boolean
  readonly onSend: (text: string) => void
}

export function MessageInput({ disabled, onSend }: Props) {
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
    <div className="flex items-end gap-2">
      <textarea
        className="flex-1 resize-none rounded-lg border border-slate-300 px-3 py-2 focus:border-blue-500 focus:outline-none"
        rows={2}
        placeholder="Ask about Quarkus…"
        value={value}
        disabled={disabled}
        onChange={(e) => setValue(e.target.value)}
        onKeyDown={onKeyDown}
      />
      <button
        type="button"
        className="rounded-lg bg-blue-600 px-4 py-2 font-medium text-white disabled:opacity-50"
        disabled={disabled || value.trim().length === 0}
        onClick={submit}
      >
        Send
      </button>
    </div>
  )
}
