// Grounding disclaimer + the Folger attribution required by CC BY-NC 3.0. Sits below the composer
// card: dark text at a light weight for contrast against the grey page gradient.
export function ChatFooterNotes() {
  return (
    <div className="mt-2 space-y-0.5">
      <p className="text-center text-[11px] font-light text-slate-900">
        DevRAG answers only from its indexed corpora — always check the cited sources.
      </p>
      <p className="text-center text-[11px] font-light text-slate-900">
        Shakespeare texts from the{' '}
        <a
          className="underline hover:text-slate-600"
          href="https://www.folgerdigitaltexts.org/"
          target="_blank"
          rel="noreferrer"
        >
          Folger Shakespeare
        </a>
        , ©&nbsp;Folger Shakespeare Library, licensed{' '}
        <a
          className="underline hover:text-slate-600"
          href="https://creativecommons.org/licenses/by-nc/3.0/"
          target="_blank"
          rel="noreferrer"
        >
          CC&nbsp;BY-NC&nbsp;3.0
        </a>
        .
      </p>
    </div>
  )
}
