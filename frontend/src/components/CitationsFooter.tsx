import type { Citation } from '../lib/types'

export function CitationsFooter({ citations }: { readonly citations: Citation[] }) {
  if (citations.length === 0) {
    return null
  }
  return (
    <div className="mt-3 border-t border-slate-200 pt-3">
      <p className="mb-2 text-[11px] font-semibold tracking-wide text-slate-400 uppercase">
        Sources
      </p>
      <ul className="space-y-2">
        {citations.map((c) => (
          <li
            key={c.id}
            className="rounded-lg border border-slate-200 bg-slate-50/70 p-2.5 transition hover:border-indigo-200 hover:bg-white"
          >
            <div className="flex items-start gap-2.5">
              <span className="mt-0.5 grid h-5 w-5 shrink-0 place-items-center rounded-md bg-indigo-100 text-[11px] font-semibold text-indigo-700">
                {c.id}
              </span>
              <div className="min-w-0 flex-1">
                <div className="flex items-center gap-2">
                  <a
                    href={c.url}
                    target="_blank"
                    rel="noreferrer"
                    className="truncate text-sm font-medium text-indigo-700 hover:underline"
                  >
                    {c.title}
                  </a>
                  {c.score > 0 && (
                    <span
                      title="similarity score"
                      className="shrink-0 rounded bg-slate-200 px-1.5 py-0.5 text-[10px] font-medium text-slate-500"
                    >
                      {c.score.toFixed(2)}
                    </span>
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
