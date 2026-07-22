import { corpusCopy } from '../../lib/corpus'
import { SearchIcon } from '../icons'

export function EmptyState({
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
        <SearchIcon className="h-6 w-6" />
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
