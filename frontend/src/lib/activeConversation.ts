const CURRENT_KEY = 'devrag.currentConversationId'

/**
 * The CURRENT conversation id (== the chat session id; one UUID per conversation). Persisted in
 * localStorage (not sessionStorage) so a reload resumes the same conversation across tabs. The
 * conversation LIST is not stored here — the backend is the source of truth (GET /api/conversations).
 */
export function getCurrentConversationId(): string | null {
  return localStorage.getItem(CURRENT_KEY)
}

/** Persist the active conversation id (call on send, switch, and "New chat"). */
export function setCurrentConversationId(id: string): void {
  localStorage.setItem(CURRENT_KEY, id)
}

/** Mint a fresh conversation id (so the backend memory window starts clean). Does not persist it. */
export function newConversationId(): string {
  return crypto.randomUUID()
}

const CORPUS_PREFIX = 'devrag.corpus.'

/** The corpus a conversation was started with — persisted so switching chats restores it. */
export function getConversationCorpus(id: string): string | null {
  return localStorage.getItem(CORPUS_PREFIX + id)
}

export function setConversationCorpus(id: string, corpus: string): void {
  localStorage.setItem(CORPUS_PREFIX + id, corpus)
}

export function clearConversationCorpus(id: string): void {
  localStorage.removeItem(CORPUS_PREFIX + id)
}
