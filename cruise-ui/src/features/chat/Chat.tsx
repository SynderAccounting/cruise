import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { useLocation } from "react-router-dom";
import { downloadFile } from "@/shared/api/download";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth } from "@/shared/hooks/useAuth";
import { useDeliveryRefusal, useDeliveryTask } from "@/features/delivery/hooks";
import { useChatModels, useTaskChat, useChatById, useSendChatMessage, useChatApprove } from "./hooks";
import { chatModelLabel, firstChoice, type ChatModelChoice } from "./chatModel";
import { ChatComposer } from "./ChatComposer";
import { ChatConversation } from "./ChatConversation";
import { ChatMenu } from "./ChatMenu";
import { BackLink, ChatPaneHeader, EditModeBadge, ModelBadge } from "./ChatParts";
import { CreateTaskModal } from "./CreateTaskModal";
import { useLiveReply } from "./useLiveReply";

/**
 * A conversation with the agent over a task's or a standalone chat's repositories. With [chatId] it is the Chat page's
 * right pane (the whole page on a phone): it fills the height, with the title, the task or "Standalone", Create task and a
 * ⋯ menu on top, the messages scrolling in between and the box at the bottom. With [taskId] it is the task's Chat tab,
 * in the flow of the task's page; the task's first message starts its chat.
 */
export function Chat({ taskId, chatId: chatIdProp }: { taskId?: string; chatId?: string }) {
  const pane = !taskId;
  const taskQuery = useTaskChat(taskId ?? null);
  const chatQuery = useChatById(chatIdProp ?? null);
  const chat = taskId ? taskQuery.data : chatQuery.data;
  const chatId = chat?.id ?? null;
  const send = useSendChatMessage(taskId ?? null, chatId);
  const approve = useChatApprove(taskId ?? null, chatId);
  const me = useAuth((s) => s.user?.email ?? null);
  // Somebody with no role in the project reads chats and writes nothing; Start phase with brief is an action on the task,
  // refused as its buttons are — the server's rule both.
  const viewOnly = useDeliveryRefusal();
  const { data: chatTask } = useDeliveryTask(taskId ?? chatQuery.data?.taskId ?? null);
  const startRefusal = viewOnly ?? chatTask?.actionRefusal ?? null;

  const [draft, setDraft] = useState("");
  const [live, clearLive] = useLiveReply(chat, taskId);
  const [showCreateTask, setShowCreateTask] = useState(false);
  // A task's chat is made by its first message: until then the box offers the model to start it on.
  const starting = !!taskId && !chat && !taskQuery.isLoading;
  const { data: models } = useChatModels(starting);
  const [picked, setPicked] = useState<ChatModelChoice | null>(null);
  const choice = picked ?? firstChoice(models);
  const scroller = useRef<HTMLDivElement>(null);
  const box = useRef<HTMLTextAreaElement>(null);
  // A chat just started from New opens with the cursor in its box.
  const focusBox = (useLocation().state as { focusBox?: boolean } | null)?.focusBox === true;
  // Whether the pane follows new text: true until the reader scrolls up, and again once they scroll back to the end.
  const following = useRef(true);

  const running = chat?.turnStatus === "RUNNING";
  const count = chat?.messages.length ?? 0;

  const loaded = !!chat;
  useEffect(() => {
    if (focusBox && loaded) box.current?.focus();
  }, [focusBox, loaded]);

  useLayoutEffect(() => {
    const el = scroller.current;
    if (el && following.current) el.scrollTop = el.scrollHeight;
  }, [count, live, running, chatId]);

  const submit = () => {
    const content = draft.trim();
    if (!content || running || send.isPending || viewOnly) return;
    if (!chatId && !taskId) return; // task mode creates the chat on the first message
    setDraft("");
    clearLive();
    following.current = true;
    // A refused message — the organization's Chat turns at their cap, say — comes back to the box, unless something
    // new was typed meanwhile: what was written is not lost to a toast.
    send.mutate(
      { content, start: chatId ? undefined : (choice ?? undefined) },
      { onError: () => setDraft((current) => (current === "" ? content : current)) },
    );
  };

  const loading = taskId ? taskQuery.isLoading : chatQuery.isLoading;
  // A standalone session is private to its author (managers excepted), so a shared URL can 403. Say why, in the server's
  // words, instead of rendering an empty conversation with a dead input box.
  // A failed poll with the chat already shown keeps it (and an open Create task form) on screen.
  const loadError = chat ? null : taskId ? taskQuery.error : chatQuery.error;
  if (loading || loadError || (!chat && !taskId)) {
    const text = loading ? "Loading chat…" : loadError ? apiErrorMessage(loadError, "Could not load this chat.") : "Chat not found.";
    return pane ? (
      <div className="flex min-h-0 flex-1 flex-col">
        <div className="border-b border-gray-200 px-4 py-2 @3xl:hidden">
          <BackLink />
        </div>
        <p className="m-auto max-w-sm whitespace-pre-line p-6 text-center text-sm text-gray-600">{text}</p>
      </div>
    ) : (
      <div className="whitespace-pre-line rounded-lg border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">{text}</div>
    );
  }

  const repos = chat?.repoTargets ?? [];
  const modelLabel = chatModelLabel(chat?.engineName, chat?.model);
  // The brief IS the last agent reply, so there is nothing to export before one exists.
  const hasBrief = chat?.messages.some((m) => m.role === "ASSISTANT") ?? false;

  const menu = chat && (
    <ChatMenu
      chat={chat}
      pane={pane}
      busy={running || approve.isPending}
      hasBrief={hasBrief}
      noMessages={count === 0}
      viewOnly={viewOnly}
      startRefusal={startRefusal}
      onExport={() => {
        // Recording the export is a write; the download is a read, open to everyone who sees the chat.
        if (!viewOnly) approve.mutate({ action: "SAVE_DOC" });
        void downloadFile(`/api/chat/${chat.id}/brief.md`);
      }}
      onStartPhase={() => approve.mutate({ action: "START_PHASE" })}
      onCreateTask={() => setShowCreateTask(true)}
    />
  );

  const conversation = <ChatConversation chat={chat} live={live} pane={pane} me={me} />;

  const composer = (
    <ChatComposer
      id={chatId ?? taskId ?? ""}
      chat={chat}
      pane={pane}
      viewOnly={viewOnly}
      draft={draft}
      onDraft={setDraft}
      onSend={submit}
      box={box}
      start={starting && models ? { models, choice, onChoice: setPicked } : null}
    />
  );

  const createTask = showCreateTask && chat && !viewOnly && (
    <CreateTaskModal
      chat={chat}
      submitting={approve.isPending}
      onClose={() => setShowCreateTask(false)}
      onSubmit={(vars) => approve.mutate({ action: "CREATE_TASK", ...vars }, { onSuccess: () => setShowCreateTask(false) })}
    />
  );

  if (!pane) {
    return (
      <div className="flex flex-col gap-4">
        <div className="flex flex-wrap items-center gap-2 text-xs text-gray-600">
          <span>Reads {repos.join(", ") || "this task's repositories"}</span>
          {modelLabel && <ModelBadge label={modelLabel} />}
          {chat?.editMode && <EditModeBadge />}
          <span className="ml-auto">{menu}</span>
        </div>
        <div className="flex flex-col gap-4">{conversation}</div>
        {composer}
        {createTask}
      </div>
    );
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      {chat && (
        <ChatPaneHeader
          chat={chat}
          me={me}
          viewOnly={viewOnly}
          busy={running || approve.isPending}
          onCreateTask={() => setShowCreateTask(true)}
          menu={menu}
        />
      )}

      <div
        ref={scroller}
        onScroll={(e) => {
          const el = e.currentTarget;
          following.current = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
        }}
        className="flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto bg-surface-2 px-4 py-5 tablet:px-5"
      >
        {conversation}
      </div>

      <div className="border-t border-gray-200 bg-surface px-4 py-3 tablet:px-5">{composer}</div>
      {createTask}
    </div>
  );
}
