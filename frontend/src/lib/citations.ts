import type { Citation } from './types'

/**
 * Renumber citations to be sequential (1, 2, 3…) in the order they first appear in the answer text,
 * and rewrite the inline `[n]` markers to match. The model cites excerpts by their retrieved rank
 * (e.g. it may write `[7]…[3]…[2]`), which reads as a gappy, out-of-order source list; this maps
 * those to first-appearance order so the footer reads 1..N and the inline markers line up.
 *
 * Pure + side-effect-free. Applied at render time, once citations are present (post-stream).
 */
export function renumberCitations(
  text: string,
  citations: readonly Citation[] | undefined,
): { text: string; citations: Citation[] } {
  if (!citations || citations.length === 0) {
    return { text, citations: citations ? [...citations] : [] }
  }
  const byId = new Map(citations.map((c) => [c.id, c]))

  // First-appearance order of cited ids in the text.
  const order: number[] = []
  for (const match of text.matchAll(/\[(\d+)\]/g)) {
    const id = Number(match[1])
    if (byId.has(id) && !order.includes(id)) order.push(id)
  }
  // Any citation never referenced inline still gets a slot, appended in its original order.
  for (const c of citations) if (!order.includes(c.id)) order.push(c.id)

  const remap = new Map(order.map((id, i) => [id, i + 1]))
  const newText = text.replace(/\[(\d+)\]/g, (full, d: string) => {
    const next = remap.get(Number(d))
    return next === undefined ? full : `[${next}]`
  })
  const newCitations = order
    .map((id) => byId.get(id))
    .filter((c): c is Citation => c !== undefined)
    .map((c) => ({ ...c, id: remap.get(c.id) as number }))

  return { text: newText, citations: newCitations }
}
