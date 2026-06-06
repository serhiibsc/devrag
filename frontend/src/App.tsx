import { AdminPanel } from './components/AdminPanel'
import { Chat } from './components/Chat'

function App() {
  // Lightweight path switch: /admin is a deliberately out-of-band operator route (ADR-016 D8.4),
  // not part of the chat flow. No router lib — keeps deps minimal, matching the D7.6 UI.
  const isAdmin = window.location.pathname.replace(/\/+$/, '') === '/admin'
  return isAdmin ? <AdminPanel /> : <Chat />
}

export default App
