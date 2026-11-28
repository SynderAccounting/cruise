import { useParams } from "react-router-dom";
import { MessageSquare } from "lucide-react";
import { Chat } from "@/features/chat/Chat";
import { ChatList } from "@/features/chat/ChatList";
import { NewChatDialog } from "@/features/chat/NewChatDialog";
import { cn } from "@/shared/ui/utils";

/**
 * Chat in two panes: the list on the left, the open chat on the right, both the page's full height. Where the page
 * is narrower than 48rem (a phone, a tablet upright) it is one or the other: the list at `/chat`, the chat with a way
 * back at `/chat/{id}`. Decided by the page's own width (a container query), so the shell's rail counts too.
 */
export function ChatPage() {
  const { chatId } = useParams<{ chatId: string }>();

  return (
    // On a phone it takes the whole screen under the top bar, edge to edge: the shell's padding would only narrow the chat.
    <div className="@container -m-4 h-[calc(100%+2rem)] tablet:m-0 tablet:h-full">
      <div className="flex h-full min-h-[480px] overflow-hidden bg-surface tablet:rounded-xl tablet:border tablet:border-gray-200">
        <section
          aria-label="Chats"
          className={cn("min-h-0 w-full flex-col @3xl:flex @3xl:w-80 @3xl:shrink-0 @3xl:border-r @3xl:border-gray-200", chatId ? "hidden" : "flex")}
        >
          <ChatList activeId={chatId} />
        </section>
        <div className={cn("min-h-0 min-w-0 flex-1 flex-col @3xl:flex", chatId ? "flex" : "hidden")}>
          {chatId ? (
            // Keyed: another chat starts with an empty box and its own scroll position.
            <Chat key={chatId} chatId={chatId} />
          ) : (
            <div className="m-auto flex max-w-sm flex-col items-center gap-3 p-6 text-center">
              <MessageSquare className="h-8 w-8 text-gray-400" aria-hidden="true" />
              <p className="text-sm text-gray-600">
                Chat with the agent: ask about the code before a task, or about a task before you approve it. Open a chat on the
                left, or start a new one.
              </p>
              <NewChatDialog large />
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
