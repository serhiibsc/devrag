import { FunnelIcon } from '../icons'

export function FilterChip({ label }: { readonly label: string }) {
  return (
    <div className="mb-2 flex items-start gap-1.5 text-[12px] leading-snug text-slate-500">
      <FunnelIcon className="mt-0.5 h-3.5 w-3.5 flex-none text-[var(--accent)]" />
      <span>
        Filtered to <span className="font-medium text-slate-700">{label}</span>
      </span>
    </div>
  )
}
