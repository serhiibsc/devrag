import { useChat } from '../hooks/useChat'
import { ChatFooterNotes } from './ChatFooterNotes'
import { ChatHeader } from './ChatHeader'
import { CorpusSelector } from './CorpusSelector'
import { MessageInput } from './MessageInput'
import { MessageList } from './message/MessageList'
import { Sidebar } from './sidebar/Sidebar'

export function Chat() {
  const {
    conversationId,
    conversations,
    messages,
    streamingIds,
    unread,
    corpus,
    setCorpus,
    currentStreaming,
    activeTitle,
    send,
    startNewChat,
    selectConversation,
    removeConversation,
  } = useChat()

  return (
    <div
      data-corpus={corpus}
      className="flex h-screen bg-gradient-to-b from-slate-50 to-slate-100 text-slate-900"
    >
      <Sidebar
        conversations={conversations}
        activeId={conversationId}
        streamingIds={streamingIds}
        unread={unread}
        onSelect={(id) => void selectConversation(id)}
        onDelete={(id) => void removeConversation(id)}
        onNewChat={startNewChat}
      />

      <div className="flex h-screen min-w-0 flex-1 flex-col">
        <ChatHeader title={activeTitle} />

        {/* The scroll container spans the full column width so the scrollbar sits at the screen
            edge; the inner div re-centers the content column. */}
        <main className="flex-1 overflow-y-auto px-6 py-6">
          <div className="mx-auto flex min-h-full w-full max-w-3xl flex-col">
            <MessageList
              messages={messages}
              streaming={currentStreaming}
              corpus={corpus}
              onExample={(q) => void send(q)}
            />
          </div>
        </main>

        <footer className="px-6 pb-4 pt-2">
          <div className="mx-auto w-full max-w-3xl">
            <div className="rounded-2xl border border-slate-300 bg-white p-3 shadow-sm transition focus-within:border-[var(--accent)] focus-within:ring-2 focus-within:ring-[var(--accent-soft)]">
              <CorpusSelector
                corpus={corpus}
                onCorpusChange={setCorpus}
                disabled={currentStreaming}
                locked={messages.length > 0}
              />
              <MessageInput
                disabled={currentStreaming}
                corpus={corpus}
                onSend={(text) => void send(text)}
              />
            </div>
            <ChatFooterNotes />
          </div>
        </footer>
      </div>
    </div>
  )
}
