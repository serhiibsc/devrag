interface Props {
  readonly corpus: string
  readonly onCorpusChange: (corpus: string) => void
  readonly character: string
  readonly onCharacterChange: (character: string) => void
  readonly disabled: boolean
  // A conversation is in progress: corpus is fixed for it (switching mid-chat would mix the memory
  // + retrieval across corpora). Start a new chat to change corpus.
  readonly locked: boolean
}

// value = corpus id sent to the backend; label = what the user sees. 'auto' lets the corpus router pick.
const CORPORA = [
  { value: 'quarkus', label: 'Quarkus' },
  { value: 'drama', label: 'Shakespeare' },
  { value: 'auto', label: 'Auto' },
]

// Suggestions for the optional speaker filter (exact stored metadata values, so the filter matches).
const DRAMA_CHARACTERS = [
  'HAMLET',
  'POLONIUS',
  'MACBETH',
  'LADY MACBETH',
  'OTHELLO',
  'IAGO',
  'CASSIO',
  'ROMEO',
  'JULIET',
  'MERCUTIO',
  'PORTIA',
  'THESEUS',
  'HELENA',
]

export function CorpusSelector({
  corpus,
  onCorpusChange,
  character,
  onCharacterChange,
  disabled,
  locked,
}: Props) {
  return (
    <div className="mb-2 flex items-center gap-2">
      <label className="text-[11px] font-medium tracking-wide text-slate-400 uppercase">
        Corpus
      </label>
      <select
        value={corpus}
        disabled={disabled || locked}
        onChange={(e) => onCorpusChange(e.target.value)}
        className="rounded-lg border border-slate-300 bg-white px-2 py-1 text-xs text-slate-700 focus:border-[var(--accent)] focus:outline-none disabled:opacity-50"
      >
        {CORPORA.map((c) => (
          <option key={c.value} value={c.value}>
            {c.label}
          </option>
        ))}
      </select>
      {corpus === 'drama' && (
        <>
          <input
            type="text"
            list="drama-characters"
            value={character}
            disabled={disabled}
            placeholder="Speaker filter — optional (e.g. HAMLET)"
            onChange={(e) => onCharacterChange(e.target.value)}
            className="flex-1 rounded-lg border border-slate-300 bg-white px-2 py-1 text-xs text-slate-700 placeholder:text-slate-400 focus:border-[var(--accent)] focus:outline-none disabled:opacity-50"
          />
          <datalist id="drama-characters">
            {DRAMA_CHARACTERS.map((c) => (
              <option key={c} value={c} />
            ))}
          </datalist>
        </>
      )}
      {locked && (
        <span className="shrink-0 text-[11px] text-slate-400">· new chat to switch</span>
      )}
    </div>
  )
}
