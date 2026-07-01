import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'

/**
 * Renders the assistant's answer as Markdown (fenced code blocks, inline code, lists, links, tables).
 * Code-block detection is robust to UNLABELED fences (```…```), which the RAG answers use: a node is
 * treated as a block when it carries a language class OR its content spans multiple lines.
 */
export function Markdown({ children }: { readonly children: string }) {
  return (
    <div className="text-[15px] leading-relaxed [&>*:last-child]:mb-0">
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        components={{
          p: ({ children }) => <p className="mb-2">{children}</p>,
          ul: ({ children }) => <ul className="mb-2 list-disc space-y-0.5 pl-5">{children}</ul>,
          ol: ({ children }) => <ol className="mb-2 list-decimal space-y-0.5 pl-5">{children}</ol>,
          a: ({ href, children }) => (
            <a href={href} target="_blank" rel="noreferrer" className="text-[var(--accent)] underline">
              {children}
            </a>
          ),
          strong: ({ children }) => <strong className="font-semibold">{children}</strong>,
          pre: ({ children }) => (
            <pre className="my-2 overflow-x-auto rounded-lg bg-slate-900 p-3 text-[13px] leading-relaxed text-slate-100">
              {children}
            </pre>
          ),
          code: ({ className, children }) => {
            const isBlock =
              Boolean(className?.includes('language-')) || String(children).includes('\n')
            return isBlock ? (
              <code className={className}>{children}</code>
            ) : (
              <code className="rounded bg-slate-100 px-1 py-0.5 text-[13px] text-pink-600">
                {children}
              </code>
            )
          },
        }}
      >
        {children}
      </ReactMarkdown>
    </div>
  )
}
