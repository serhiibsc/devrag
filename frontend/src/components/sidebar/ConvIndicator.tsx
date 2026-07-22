// A generating spinner, an unread dot, or nothing. The spinner stays visible on hover (delete is
// disabled while streaming anyway); only the unread dot yields to the delete button.
export function ConvIndicator({
  streaming,
  unread,
}: {
  readonly streaming: boolean
  readonly unread: boolean
}) {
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
