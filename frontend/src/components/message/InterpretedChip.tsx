import { HistoryIcon } from '../icons'

export function InterpretedChip({ text }: { readonly text: string }) {
  return (
    <div className="mb-2 flex items-start gap-1.5 text-[12px] leading-snug text-slate-500">
      <HistoryIcon className="mt-0.5 h-3.5 w-3.5 flex-none text-[var(--accent)]" />
      <span>
        Interpreted as <span className="font-medium text-slate-700">“{text}”</span>
      </span>
    </div>
  )
}
