import { corpusLabels } from './corpus'
import type { Citation } from './types'

/**
 * Build the paste-ready markdown for the answer copy button: an optional context preamble (the
 * "Interpreted as" / "Filtered to" chips, so the paste records how DevRAG understood the question),
 * the (renumbered) answer text, then a `Sources` section mirroring the footer — numbered title
 * links with the same stats badges (FTLN for drama, similarity %) and the evidence snippet as a
 * nested quote. Self-contained on purpose: pasted into an issue/chat, the `[n]` markers still
 * resolve and each source can be verified without the UI.
 */
export function buildCopyMarkdown(
  text: string,
  citations?: readonly Citation[],
  context?: {
    readonly interpretedAs?: string
    readonly inferredFilter?: string
    readonly usedCorpora?: string[]
  },
): string {
  const preamble = [
    context?.interpretedAs ? `> Interpreted as “${context.interpretedAs}”` : null,
    context?.inferredFilter ? `> Filtered to ${context.inferredFilter}` : null,
  ]
    .filter(Boolean)
    .join('\n')
  const body = preamble ? `${preamble}\n\n${text}` : text
  if (!citations || citations.length === 0) {
    return body
  }
  const sources = citations.map((c) => {
    const stats = [
      c.ftln != null ? `FTLN ${c.ftln}` : null,
      c.score > 0 ? `${Math.round(c.score * 100)}%` : null,
    ]
      .filter(Boolean)
      .join(', ')
    const suffix = stats ? ` — ${stats}` : ''
    const head = `${c.id}. [${c.title}](${c.url})${suffix}`
    const snippet = c.snippet?.trim()
    return snippet ? `${head}\n   > ${snippet.replaceAll(/\s+/g, ' ')}` : head
  })
  const heading =
    context?.usedCorpora && context.usedCorpora.length > 0
      ? `**Sources: ${corpusLabels(context.usedCorpora)}**`
      : '**Sources**'
  return `${body}\n\n---\n\n${heading}\n\n${sources.join('\n')}`
}
