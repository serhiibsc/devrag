interface Props {
  readonly corpus: string
  readonly onCorpusChange: (corpus: string) => void
  readonly disabled: boolean
  readonly locked: boolean
}

const CORPORA = [
  { value: 'quarkus', label: 'Quarkus' },
  { value: 'drama', label: 'Shakespeare' },
  { value: 'auto', label: 'Auto' },
]

export function CorpusSelector({ corpus, onCorpusChange, disabled, locked }: Props) {
  // aria-disabled instead of the disabled attribute: a truly disabled button doesn't receive hover
  // in every browser, so the "why can't I click this" tooltip never shows. The reason renders via
  // the custom data-tip tooltip (fast; the native title's ~1s delay can't be tuned); the click
  // guard lives in onClick. Locked keeps a normal cursor — the phrase alone explains it; only the
  // transient "wait for the stream" state shows not-allowed.
  const inert = disabled || locked
  let reason: string | undefined
  if (locked) {
    reason = 'Start a new chat to switch corpus'
  } else if (disabled) {
    reason = 'Wait for the current answer to finish'
  }
  return (
    <div className="mb-2 flex gap-1.5">
      {CORPORA.map((c) => {
        const active = c.value === corpus
        let stateClasses = 'hover:border-[var(--accent)] hover:text-[var(--accent)]'
        if (inert) {
          stateClasses = locked ? 'opacity-50' : 'cursor-not-allowed opacity-50'
        } else if (active) {
          stateClasses = ''
        }
        return (
          <button
            key={c.value}
            type="button"
            data-corpus={c.value}
            aria-disabled={inert}
            aria-pressed={active}
            data-tip={reason}
            onClick={() => {
              if (!inert) onCorpusChange(c.value)
            }}
            className={`rounded-full border px-3 py-1 text-xs font-medium transition ${
              active ? 'border-transparent text-white' : 'border-slate-300 text-slate-600'
            } ${stateClasses}`}
            style={active ? { backgroundColor: 'var(--accent)' } : undefined}
          >
            {c.label}
          </button>
        )
      })}
    </div>
  )
}
