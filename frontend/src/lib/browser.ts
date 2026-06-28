const BROWSER_KEY = 'devrag.browserId'

/**
 * Stable per-browser id (localStorage, not sessionStorage): scopes every conversation API call so
 * a browser only ever sees the conversations it created. Minted once and reused across tabs and
 * reloads. Distinct from a conversation id — one browser owns many conversations.
 */
export function getBrowserId(): string {
  let id = localStorage.getItem(BROWSER_KEY)
  if (!id) {
    id = crypto.randomUUID()
    localStorage.setItem(BROWSER_KEY, id)
  }
  return id
}
