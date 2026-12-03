import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useAuth } from "@/shared/hooks/useAuth";
import { useWebSocketSubscribe } from "@/shared/hooks/useWebSocket";
import type { Chat } from "./api";

/** What the live stream sends once a turn's reply is whole and saved. */
const DONE_MARKER = "[[CHAT_DONE]]";

/**
 * The reply the agent is writing in [chat] (a task's, [taskId], or a standalone one), as its chunks come over the live
 * connection; "" while none is. The chat is read again once the reply is whole. The streamed text goes then — or, when
 * the closing marker was lost with a dropped connection, once a read of the chat says no turn runs: its reply is among
 * the messages by then. A chunk of a turn the chat does not show yet (another person's question) reads the chat at once,
 * rather than at its next poll. Answers the text, and what empties it before a new question.
 */
export function useLiveReply(chat: Chat | null | undefined, taskId: string | undefined): [string, () => void] {
  const qc = useQueryClient();
  const projectId = useAuth((s) => s.currentProjectId);
  const [live, setLive] = useState("");
  const chatId = chat?.id ?? null;
  const running = chat?.turnStatus === "RUNNING";
  const count = chat?.messages.length ?? 0;

  // [fresh]: a read under way is dropped for a new one, which has the saved reply; otherwise it is waited for, not
  // started again with every chunk.
  const readChat = (fresh: boolean) => {
    void qc.invalidateQueries({ queryKey: ["chat", "task", taskId] }, { cancelRefetch: fresh });
    void qc.invalidateQueries({ queryKey: ["chat", "chat", chatId] }, { cancelRefetch: fresh });
  };

  useWebSocketSubscribe(chatId && projectId ? `/topic/project/${projectId}/chat/${chatId}` : null, (body) => {
    const chunk = typeof body === "string" ? body : String(body);
    if (chunk.includes(DONE_MARKER)) {
      setLive("");
      readChat(true);
      return;
    }
    if (!running) readChat(false);
    setLive((prev) => prev + chunk);
  });

  useEffect(() => {
    if (!running) setLive("");
  }, [running, count, chatId]);

  return [live, () => setLive("")];
}
