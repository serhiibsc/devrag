const SESSION_KEY = 'devrag.sessionId'

/**
 * One conversation id per browser tab (sessionStorage, not localStorage): "tab = conversation"
 * is the right lifetime for the backend's MessageChatMemoryAdvisor (ADR-015 D7.7). Closing the
 * tab resets the conversation.
 */
export function getSessionId(): string {
  let id = sessionStorage.getItem(SESSION_KEY)
  if (!id) {
    id = crypto.randomUUID()
    sessionStorage.setItem(SESSION_KEY, id)
  }
  return id
}
