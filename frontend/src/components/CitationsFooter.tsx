import type { Citation } from '../lib/types'

export function CitationsFooter({ citations }: { citations: Citation[] }) {
  if (citations.length === 0) {
    return null
  }
  return (
    <div className="mt-3 border-t border-slate-200 pt-2 text-sm">
      <p className="mb-1 font-medium text-slate-600">Sources</p>
      <ul className="space-y-1">
        {citations.map((c) => (
          <li key={c.id} className="text-slate-500">
            <span className="text-slate-400">[{c.id}]</span>{' '}
            <a
              href={c.url}
              target="_blank"
              rel="noreferrer"
              className="text-blue-600 hover:underline"
            >
              {c.title}
            </a>
          </li>
        ))}
      </ul>
    </div>
  )
}
