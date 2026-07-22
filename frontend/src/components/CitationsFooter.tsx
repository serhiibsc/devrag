import { corpusLabels } from '../lib/corpus'
import type { Citation } from '../lib/types'

// `usedCorpora` (auto mode only) rides the heading — "Sources: Shakespeare, Quarkus" — rather than
// a second line above the list. Never shown on a refusal: no citations → the footer renders nothing.
export function CitationsFooter({
  citations,
  usedCorpora,
}: {
  readonly citations: Citation[]
  readonly usedCorpora?: string[]
}) {
  if (citations.length === 0) {
    return null
  }
  const hasCorpora = usedCorpora != null && usedCorpora.length > 0
  return (
    <div className="mt-3 border-t border-slate-200 pt-3">
      <p className="mb-2 text-[11px] font-semibold tracking-wide text-slate-400">
        Sources
        {hasCorpora && <span className="text-slate-500">: {corpusLabels(usedCorpora)}</span>}
      </p>
      <ul className="space-y-2">
        {citations.map((c) => (
          <li
            key={c.id}
            className="rounded-lg border border-slate-200 bg-slate-50/70 p-2.5 transition hover:border-[var(--accent-soft)] hover:bg-white"
          >
            <div className="flex items-start gap-2.5">
              <span className="mt-0.5 grid h-5 w-5 shrink-0 place-items-center rounded-md bg-[var(--accent-soft)] text-[11px] font-semibold text-[var(--accent)]">
                {c.id}
              </span>
              <div className="min-w-0 flex-1">
                <div className="flex items-center gap-2">
                  <a
                    href={c.url}
                    target="_blank"
                    rel="noreferrer"
                    title="Opens the source and highlights the quoted line"
                    className="truncate text-sm font-medium text-[var(--accent)] hover:underline"
                  >
                    {c.title}
                  </a>
                  {c.ftln != null && (
                    <span
                      title="Folger Through Line Number"
                      className="shrink-0 rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-medium text-amber-700"
                    >
                      FTLN {c.ftln}
                    </span>
                  )}
                  {c.score > 0 && (
                    <span
                      title="similarity score"
                      className="shrink-0 rounded bg-slate-200 px-1.5 py-0.5 text-[10px] font-medium text-slate-500"
                    >
                      {Math.round(c.score * 100)}%
                    </span>
                  )}
                  {c.contextUrl && (
                    <a
                      href={c.contextUrl}
                      target="_blank"
                      rel="noreferrer"
                      title="Open the Folger reader at the start of the speech (read it in context)"
                      className="shrink-0 text-[10px] font-medium text-slate-400 hover:text-[var(--accent)] hover:underline"
                    >
                      Speech start ↗
                    </a>
                  )}
                </div>
                {c.snippet && (
                  <p className="mt-1 line-clamp-2 text-xs leading-snug text-slate-500">
                    {c.snippet}
                  </p>
                )}
              </div>
            </div>
          </li>
        ))}
      </ul>
    </div>
  )
}
