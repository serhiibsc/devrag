import type { ConversationSummary } from '../../lib/types'
import { PlusIcon, SearchIcon, TrashIcon } from '../icons'
import { ConvIndicator } from './ConvIndicator'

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
          <SearchIcon className="h-5 w-5" />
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
          <PlusIcon className="h-4 w-4" />
          New chat
        </button>
      </div>

      <nav className="mt-3 flex-1 overflow-y-auto px-2 pb-3">
        {conversations.length === 0 ? (
          <p className="px-3 py-2 text-sm text-slate-400">No conversations yet</p>
        ) : (
          <ul className="space-y-0.5">
            {conversations.map((c) => (
              <li key={c.id}>
                <div
                  className={`group flex items-center gap-1 rounded-lg px-2 ${
                    c.id === activeId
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
                    <TrashIcon className="h-4 w-4" />
                  </button>
                </div>
              </li>
            ))}
          </ul>
        )}
      </nav>
    </aside>
  )
}
