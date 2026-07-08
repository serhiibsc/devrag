import type { ConversationSummary } from '../lib/types'

interface Props {
  readonly conversations: ConversationSummary[]
  readonly activeId: string | null
  readonly streamingIds: ReadonlySet<string>
  readonly unread: string[]
  readonly onSelect: (id: string) => void
  readonly onDelete: (id: string) => void
  readonly onNewChat: () => void
}

export function Sidebar({
  conversations,
  activeId,
  streamingIds,
  unread,
  onSelect,
  onDelete,
  onNewChat,
}: Props) {
  return (
    <aside className="flex h-screen w-72 shrink-0 flex-col border-r border-slate-200 bg-white">
      <div className="flex items-center gap-3 border-b border-slate-200/70 px-4 py-3">
        <div className="grid h-9 w-9 place-items-center rounded-xl bg-gradient-to-br from-[var(--accent-from)] to-[var(--accent-to)] text-white shadow-sm">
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
            <circle cx="11" cy="11" r="8" />
            <path d="m21 21-4.3-4.3" />
          </svg>
        </div>
        <div className="min-w-0">
          <h1 className="truncate text-base font-semibold leading-tight text-slate-900">DevRAG</h1>
          <p className="truncate text-xs text-slate-500">Grounded RAG · docs + drama</p>
        </div>
      </div>

      <div className="px-3 pt-3">
        <button
          type="button"
          onClick={onNewChat}
          className="inline-flex w-full items-center justify-center gap-1.5 rounded-lg bg-gradient-to-br from-[var(--accent-from)] to-[var(--accent-to)] px-3 py-2 text-sm font-medium text-white shadow-sm transition hover:opacity-90"
        >
          <svg
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth="2"
            strokeLinecap="round"
            strokeLinejoin="round"
            className="h-4 w-4"
            aria-hidden="true"
          >
            <path d="M12 5v14M5 12h14" />
          </svg>
          New chat
        </button>
      </div>

      <nav className="mt-3 flex-1 overflow-y-auto px-2 pb-3">
        {conversations.length === 0 ? (
          <p className="px-3 py-2 text-sm text-slate-400">No conversations yet</p>
        ) : (
          <ul className="space-y-0.5">
            {conversations.map((c) => {
              const active = c.id === activeId
              return (
                <li key={c.id}>
                  <div
                    className={`group flex items-center gap-1 rounded-lg px-2 ${
                      active
                        ? 'bg-[var(--accent-soft)] text-[var(--accent)] ring-1 ring-[var(--accent-soft)]'
                        : 'text-slate-700 hover:bg-slate-100'
                    }`}
                  >
                    <button
                      type="button"
                      onClick={() => onSelect(c.id)}
                      title={c.title ?? 'New chat'}
                      className="flex-1 truncate py-2 text-left text-sm"
                    >
                      {c.title ?? 'New chat'}
                    </button>
                    <ConvIndicator
                      streaming={streamingIds.has(c.id)}
                      unread={unread.includes(c.id)}
                    />
                    <button
                      type="button"
                      onClick={() => onDelete(c.id)}
                      disabled={streamingIds.has(c.id)}
                      aria-label="Delete conversation"
                      title="Delete conversation"
                      className="shrink-0 rounded-md p-1 text-slate-400 opacity-0 transition hover:bg-red-50 hover:text-red-600 focus-visible:opacity-100 group-hover:opacity-100 disabled:cursor-not-allowed disabled:opacity-30"
                    >
                      <svg
                        viewBox="0 0 24 24"
                        fill="none"
                        stroke="currentColor"
                        strokeWidth="2"
                        strokeLinecap="round"
                        strokeLinejoin="round"
                        className="h-4 w-4"
                        aria-hidden="true"
                      >
                        <path d="M3 6h18" />
                        <path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2" />
                        <path d="M10 11v6M14 11v6" />
                      </svg>
                    </button>
                  </div>
                </li>
              )
            })}
          </ul>
        )}
      </nav>
    </aside>
  )
}

// A generating spinner, an unread dot, or nothing. The spinner stays visible on hover (delete is
// disabled while streaming anyway); only the unread dot yields to the delete button.
function ConvIndicator({ streaming, unread }: { readonly streaming: boolean; readonly unread: boolean }) {
  if (streaming) {
    return (
      <span
        className="h-3 w-3 shrink-0 animate-spin rounded-full border-2 border-slate-300 border-t-[var(--accent)]"
        aria-label="Generating an answer"
      />
    )
  }
  if (unread) {
    return (
      <span
        className="h-2 w-2 shrink-0 rounded-full bg-[var(--accent)] group-hover:hidden"
        aria-label="New answer"
      />
    )
  }
  return null
}
