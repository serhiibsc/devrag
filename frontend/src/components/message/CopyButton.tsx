import { useState } from 'react'

const COPIED_RESET_MS = 1500

export function CopyButton({ text }: { readonly text: string }) {
  const [copied, setCopied] = useState(false)
  return (
    <button
      type="button"
      title="Copy the answer with its sources (markdown)"
      onClick={() => {
        void navigator.clipboard.writeText(text)
        setCopied(true)
        setTimeout(() => setCopied(false), COPIED_RESET_MS)
      }}
      className="rounded-md px-1.5 py-0.5 text-[11px] font-medium text-slate-400 opacity-0 transition hover:bg-slate-100 hover:text-slate-600 group-hover:opacity-100"
    >
      {copied ? 'Copied ✓' : 'Copy'}
    </button>
  )
}
