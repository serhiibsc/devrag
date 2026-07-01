// Per-corpus UI copy. Keyed by the corpus id sent to the backend ('quarkus' | 'drama' | 'auto');
// drives the empty-state heading/examples and the input placeholder so the chrome follows the toggle.
//
// An example carries an optional `character`: clicking a drama example sets the metadata filter so
// retrieval is reliable (semantic-only recall over the plays is ~13%; filtering to the speaker lifts
// it to ~79%) — and visibly demonstrates the filter, the milestone's headline feature.

export interface CorpusExample {
  readonly q: string
  readonly character?: string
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

// Drama examples pin the speaker, so retrieval filters to that character's speeches → reliable.
const DRAMA_EXAMPLES: readonly CorpusExample[] = [
  { q: 'What does Hamlet say about death?', character: 'HAMLET' },
  { q: 'What does Macbeth see before murdering Duncan?', character: 'MACBETH' },
  { q: 'What does Iago call jealousy?', character: 'IAGO' },
  { q: "What is Polonius's advice to Laertes?", character: 'POLONIUS' },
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
      'Grounded answers from the Folger Shakespeare plays, cited to the line. Tip: an example sets the speaker filter.',
    placeholder: 'Ask about a play, character, or line…',
    examples: DRAMA_EXAMPLES,
  },
  auto: {
    title: 'Ask anything',
    subtitle:
      'The corpus router picks the Quarkus docs or the Shakespeare plays for you — grounded and cited.',
    placeholder: 'Ask about Quarkus or Shakespeare…',
    // Distinctive enough to retrieve without a speaker filter, and to show the router pick each way.
    examples: [
      { q: 'How do I enable CORS in Quarkus?' },
      { q: "What's the famous dagger line in Macbeth?" },
    ],
  },
}

export function corpusCopy(corpus: string): CorpusCopy {
  return CORPUS_COPY[corpus] ?? CORPUS_COPY.quarkus
}
