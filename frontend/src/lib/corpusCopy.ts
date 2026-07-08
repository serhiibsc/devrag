// Per-corpus UI copy. Keyed by the corpus id sent to the backend ('quarkus' | 'drama' | 'auto');
// drives the empty-state heading/examples and the input placeholder so the chrome follows the toggle.  

export interface CorpusExample {
  readonly q: string
}

export interface CorpusCopy {
  readonly title: string
  readonly subtitle: string
  readonly placeholder: string
  readonly examples: readonly CorpusExample[]
}

const QUARKUS_EXAMPLES: readonly CorpusExample[] = [
  { q: 'How do I enable CORS in Quarkus?' },
  { q: 'How do I configure a datasource in Quarkus?' },
  { q: 'How do I use Hibernate ORM with Panache?' },
]

const DRAMA_EXAMPLES: readonly CorpusExample[] = [
  { q: 'What does Hamlet say about death?' },
  { q: 'What does Macbeth see before murdering Duncan?' },
  { q: 'What does Iago call jealousy?' },
  { q: "What is Polonius's advice to Laertes?" },
]

export const CORPUS_COPY: Record<string, CorpusCopy> = {
  quarkus: {
    title: 'Ask about Quarkus',
    subtitle: 'Grounded answers from the official Quarkus documentation, with cited sources.',
    placeholder: 'Ask about Quarkus…',
    examples: QUARKUS_EXAMPLES,
  },
  drama: {
    title: 'Ask about Shakespeare',
    subtitle:
      'Grounded answers from the Folger Shakespeare plays, cited to the line. The speaker filter is inferred from your question.',
    placeholder: 'Ask about a play, character, or line…',
    examples: DRAMA_EXAMPLES,
  },
  auto: {
    title: 'Ask anything',
    subtitle:
      'The corpus router picks the Quarkus docs or the Shakespeare plays for you — grounded and cited.',
    placeholder: 'Ask about Quarkus or Shakespeare…',
    examples: [
      { q: 'How do I enable CORS in Quarkus?' },
      { q: "What's the famous dagger line in Macbeth?" },
    ],
  },
}

export function corpusCopy(corpus: string): CorpusCopy {
  return CORPUS_COPY[corpus] ?? CORPUS_COPY.quarkus
}
