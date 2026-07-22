// The chat title floats in a pill (mirrors the composer card) — no full-width border, so nothing
// has to line up with the sidebar header's divider.
export function ChatHeader({ title }: { readonly title: string }) {
  return (
    <header className="px-6 pb-1 pt-4">
      <div className="mx-auto flex w-full min-w-0 max-w-3xl justify-center">
        <h1 className="max-w-full truncate rounded-full border border-slate-200 bg-white px-4 py-1.5 text-sm font-semibold text-slate-800 shadow-sm">
          {title}
        </h1>
      </div>
    </header>
  )
}
