import { useEffect, useLayoutEffect, useMemo, useRef, useState, type FormEvent } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import * as Dialog from "@radix-ui/react-dialog";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { AlertTriangle, ArrowLeft, Check, FileDown, Lock, MoreHorizontal, PencilLine, Plus, Rocket, Send, Trash2 } from "lucide-react";
import { useQueryClient } from "@tanstack/react-query";
import { downloadFile } from "@/shared/api/download";
import { Markdown } from "@/shared/ui/Markdown";
import { cn } from "@/shared/ui/utils";
import { useWebSocketSubscribe } from "@/shared/hooks/useWebSocket";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { projectPath, taskPath, useProjectKey } from "@/shared/routes";
import { LOCAL_SESSIONS_REASON, useLocalSessions } from "@/features/organization/hooks";
import { useDeliveryRefusal, useDeliveryTask } from "@/features/delivery/hooks";
import { Refusal } from "@/shared/ui/Refusal";
import {
  useChatModels,
  useTaskChat,
  useChatById,
  useSendChatMessage,
  useChatApprove,
  useSetChatMode,
  useDeleteChat,
} from "./hooks";
import { ChatModelSelect } from "./ChatModelSelect";
import { chatModelLabel, firstChoice, type ChatModelChoice } from "./chatModel";
import type { Chat as Chat, ChatMessage } from "./api";
import { CreateTaskModal } from "./CreateTaskModal";
import { chatTitle, personName } from "./format";

const DONE_MARKER = "[[CHAT_DONE]]";

const MENU_ITEM =
  "flex min-h-9 cursor-default select-none items-center gap-2.5 rounded-md px-2 py-1.5 text-[13px] text-gray-800 outline-none data-[disabled]:text-gray-400 data-[highlighted]:bg-gray-100";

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
  const { available: localSessions } = useLocalSessions();
  const me = useAuth((s) => s.user?.email ?? null);
  const qc = useQueryClient();
  // Somebody with no role in the project reads chats and writes nothing; Start phase with brief is an action on the task,
  // refused as its buttons are — the server's rule both.
  const viewOnly = useDeliveryRefusal();
  const { data: chatTask } = useDeliveryTask(taskId ?? chatQuery.data?.taskId ?? null);
  const startRefusal = viewOnly ?? chatTask?.actionRefusal ?? null;

  const [draft, setDraft] = useState("");
  const [live, setLive] = useState("");
  const [now, setNow] = useState(() => Date.now());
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
  const msgs = useMemo(() => chat?.messages ?? [], [chat?.messages]);

  // Tick once a second while a turn runs so the elapsed timer updates live.
  useEffect(() => {
    if (!running) return;
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [running]);

  const projectId = useAuth((s) => s.currentProjectId);
  useWebSocketSubscribe(chatId && projectId ? `/topic/project/${projectId}/chat/${chatId}` : null, (body) => {
    const chunk = typeof body === "string" ? body : String(body);
    if (chunk.includes(DONE_MARKER)) {
      setLive("");
      qc.invalidateQueries({ queryKey: ["chat", "task", taskId] });
      qc.invalidateQueries({ queryKey: ["chat", "chat", chatId] });
      return;
    }
    setLive((prev) => prev + chunk);
  });

  const loaded = !!chat;
  useEffect(() => {
    if (focusBox && loaded) box.current?.focus();
  }, [focusBox, loaded]);

  useLayoutEffect(() => {
    const el = scroller.current;
    if (el && following.current) el.scrollTop = el.scrollHeight;
  }, [msgs.length, live, running, chatId]);

  // The brief IS the last agent reply, so there is nothing to export before one exists.
  const hasBrief = useMemo(() => msgs.some((m) => m.role === "ASSISTANT"), [msgs]);
  const grouped = useMemo(() => groupByPhase(msgs), [msgs]);
  // Reply latency = gap from the message preceding each ASSISTANT reply (normally the user's question).
  const latencyById = useMemo(() => {
    const map = new Map<string, number>();
    for (let i = 1; i < msgs.length; i++) {
      const m = msgs[i];
      const prev = msgs[i - 1];
      if (m.role !== "ASSISTANT" || !m.createdAt || !prev.createdAt) continue;
      const secs = (new Date(m.createdAt).getTime() - new Date(prev.createdAt).getTime()) / 1000;
      if (Number.isFinite(secs) && secs >= 0) map.set(m.id, secs);
    }
    return map;
  }, [msgs]);

  // While a turn runs, count from the last (just-sent) message so the wait is visible and survives reloads.
  const lastCreatedAt = msgs.length ? msgs[msgs.length - 1].createdAt : null;
  const elapsed = running && lastCreatedAt ? Math.max(0, (now - new Date(lastCreatedAt).getTime()) / 1000) : null;

  const submit = (event?: FormEvent) => {
    event?.preventDefault();
    const content = draft.trim();
    if (!content || running || send.isPending || viewOnly) return;
    if (!chatId && !taskId) return; // task mode creates the chat on the first message
    setDraft("");
    setLive("");
    setNow(Date.now());
    following.current = true;
    // A refused message — the organization's Chat turns at their cap, say — comes back to the box, unless something
    // new was typed meanwhile: what was written is not lost to a toast.
    send.mutate(
      { content, start: chatId ? undefined : (choice ?? undefined) },
      { onError: () => setDraft((current) => (current === "" ? content : current)) },
    );
  };

  const loading = taskId ? taskQuery.isLoading : chatQuery.isLoading;
  // A standalone session is private to its author (managers excepted), so a shared URL can 403. Say so
  // instead of rendering an empty conversation with a dead input box.
  // A failed poll with the chat already shown keeps it (and an open Create task form) on screen.
  const loadError = (taskId ? taskQuery.error : chatQuery.error) && !chat;
  if (loading || loadError || (!chat && !taskId)) {
    const status = (loadError as { response?: { status?: number; data?: { message?: string } } } | null)?.response;
    const text = loading
      ? "Loading chat…"
      : status?.status === 403
        ? (status.data?.message ?? "This chat belongs to another user.")
        : loadError
          ? "Could not load this chat."
          : "Chat not found.";
    return pane ? (
      <div className="flex min-h-0 flex-1 flex-col">
        <div className="border-b border-gray-200 px-4 py-2 @3xl:hidden">
          <BackLink />
        </div>
        <p className="m-auto max-w-sm p-6 text-center text-sm text-gray-600">{text}</p>
      </div>
    ) : (
      <div className="rounded-lg border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">{text}</div>
    );
  }

  const noMessages = msgs.length === 0;
  const repos = chat?.repoTargets ?? [];
  const modelLabel = chatModelLabel(chat?.engineName, chat?.model);
  const failed = chat?.turnStatus === "FAILED";

  const menu = chat && (
    <ChatMenu
      chat={chat}
      pane={pane}
      busy={running || approve.isPending}
      hasBrief={hasBrief}
      noMessages={noMessages}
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

  const conversation = (
    <>
      {noMessages && live === "" && !running && (
        <p className={cn("text-center text-sm text-gray-600", pane ? "m-auto max-w-md" : "rounded-lg border border-gray-200 bg-surface p-6")}>
          {pane
            ? `Ask the agent about the code in ${repos.join(", ") || "these repositories"}. ${chat?.editMode ? "Edit mode is on: it may change files." : "It reads and changes nothing."}`
            : "No messages yet. Ask the agent anything about this task or the code."}
        </p>
      )}
      {grouped.length === 1 && grouped[0].phase === GENERAL
        ? grouped[0].messages.map((m) => <MessageBubble key={m.id} message={m} latencySeconds={latencyById.get(m.id)} me={me} />)
        : grouped.map((group) => (
            <details key={group.phase} open className="group flex flex-col">
              <summary className="mb-3 cursor-pointer select-none text-xs font-semibold uppercase tracking-wide text-gray-500">
                {group.phase}
              </summary>
              <div className="flex flex-col gap-4">
                {group.messages.map((m) => (
                  <MessageBubble key={m.id} message={m} latencySeconds={latencyById.get(m.id)} me={me} />
                ))}
              </div>
            </details>
          ))}
      {running && live === "" && (
        <div className="flex flex-col gap-1">
          <span className="text-xs font-medium text-gray-600">
            {/* Only the state is announced; the seconds would be read out every second. */}
            <span role="status">Agent · thinking</span>
            {elapsed != null && <span aria-hidden="true"> · {formatDuration(elapsed)}</span>}
          </span>
          <span className="inline-flex w-fit items-center gap-1 rounded-2xl rounded-bl-md border border-gray-200 bg-surface px-4 py-3">
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-gray-400" />
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-gray-400 [animation-delay:150ms]" />
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-gray-400 [animation-delay:300ms]" />
          </span>
        </div>
      )}
      {live !== "" && (
        <div className="flex flex-col gap-1">
          <span className="text-xs font-medium text-gray-600">
            Agent · writing{elapsed != null ? ` · ${formatDuration(elapsed)}` : ""}
          </span>
          <div className="rounded-2xl rounded-bl-md border border-blue-200 bg-surface px-4 py-3">
            <pre className="whitespace-pre-wrap font-sans text-sm leading-relaxed text-gray-800 [overflow-wrap:anywhere]">{live}</pre>
          </div>
        </div>
      )}
    </>
  );

  const composer = localSessions ? (
    <form onSubmit={submit} className="@container flex flex-col gap-2">
      {failed && !running && (
        <p role="status" className="flex items-start gap-2 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          The agent's last reply failed. Send your message again.
        </p>
      )}
      {viewOnly && (
        <p id={`chat-refused-${chatId ?? taskId}`} className="flex items-start gap-2 text-sm text-gray-600">
          <Lock className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          {viewOnly}
        </p>
      )}
      <label htmlFor={`chat-box-${chatId ?? taskId}`} className="sr-only">
        Message the agent
      </label>
      <textarea
        id={`chat-box-${chatId ?? taskId}`}
        ref={box}
        className={cn("input resize-none", pane ? "min-h-[72px]" : "min-h-[88px] resize-y")}
        placeholder={running ? "Waiting for the agent…" : "Ask the agent…"}
        value={draft}
        disabled={running || !!viewOnly}
        aria-describedby={viewOnly ? `chat-refused-${chatId ?? taskId}` : undefined}
        onChange={(e) => setDraft(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) submit();
        }}
      />
      <div className="flex flex-wrap items-center justify-between gap-2">
        {/* One line at any width: what does not fit the composer's own width — not the screen's — is left out, the
            status's whole sentence stays in its tooltip. */}
        <span
          className="inline-flex min-w-0 items-center gap-1.5 text-xs text-gray-600"
          title={
            chat?.editMode
              ? `Edit mode: the agent may change files in ${repos[0] ?? "the main repository"}`
              : "Read only: the agent reads the repositories and changes nothing"
          }
        >
          {chat?.editMode ? (
            <>
              <PencilLine className="h-3.5 w-3.5 shrink-0 text-amber-700" aria-hidden="true" />
              <span className="sr-only @md:not-sr-only">
                Edit mode<span className="hidden @4xl:inline">: the agent may change files in {repos[0] ?? "the main repository"}</span>
              </span>
            </>
          ) : (
            <>
              <Lock className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span className="sr-only @md:not-sr-only">
                Read only<span className="hidden @4xl:inline">: the agent reads the repositories and changes nothing</span>
              </span>
            </>
          )}
        </span>
        <span className="ml-auto flex min-w-0 items-center gap-3">
          {starting && models && models.engines.length > 0 && (
            <span className="flex min-w-0 items-center gap-2">
              <label
                htmlFor={`chat-model-${taskId}`}
                title="The model this chat will answer on"
                className="sr-only text-xs text-gray-600 @xl:not-sr-only"
              >
                Model
              </label>
              <ChatModelSelect
                id={`chat-model-${taskId}`}
                models={models}
                value={choice}
                onChange={setPicked}
                className="w-40 max-w-full @xl:w-52"
              />
            </span>
          )}
          <span className="hidden text-xs text-gray-500 @3xl:inline">{sendShortcut()} to send</span>
          <Refusal reason={viewOnly} side="top">
            {(refused) => (
              <button
                type="submit"
                {...refused}
                // A refusal keeps Send focusable, its reason the tooltip; submit() sends nothing then.
                disabled={!viewOnly && (running || draft.trim() === "")}
                className={cn(
                  "inline-flex h-[var(--ctrl-h)] items-center gap-1.5 rounded-lg px-4 text-sm font-semibold disabled:bg-gray-100 disabled:text-gray-400",
                  viewOnly ? "cursor-not-allowed bg-gray-100 text-gray-400" : "bg-blue-600 text-white hover:bg-blue-700 dark:hover:bg-blue-500",
                )}
              >
                <Send className="h-4 w-4" aria-hidden="true" /> Send
              </button>
            )}
          </Refusal>
        </span>
      </div>
    </form>
  ) : (
    <div className="rounded-lg border border-blue-200 bg-blue-50 p-4 text-sm text-blue-800">{LOCAL_SESSIONS_REASON}</div>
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
      <header className="flex flex-col gap-1.5 border-b border-gray-200 px-4 py-3 tablet:px-5">
        <div className="-ml-1 @3xl:hidden">
          <BackLink />
        </div>
        <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
          <h2 className="line-clamp-2 min-w-0 flex-[1_1_240px] text-[17px] font-semibold leading-6 text-gray-900">{chat && chatTitle(chat)}</h2>
          <div className="flex shrink-0 items-center gap-2">
            {chat?.issueKey ? (
              <TaskLink issueKey={chat.issueKey} />
            ) : (
              <span className="rounded-md bg-gray-100 px-2 text-xs font-medium leading-6 text-gray-700">{chat?.taskId ? "Task" : "Standalone"}</span>
            )}
            {modelLabel && <ModelBadge label={modelLabel} />}
            {chat?.editMode && <EditModeBadge />}
            {chat && !chat.taskId && (
              <Refusal reason={viewOnly} side="bottom">
                {(refused) => (
                  <button
                    type="button"
                    {...refused}
                    onClick={() => !viewOnly && setShowCreateTask(true)}
                    disabled={!viewOnly && (running || approve.isPending || noMessages)}
                    title={!viewOnly && noMessages ? "Ask the agent something first" : undefined}
                    className={cn(
                      "inline-flex h-[var(--ctrl-h)] items-center gap-1.5 rounded-lg border border-gray-300 bg-surface px-3 text-sm font-medium disabled:text-gray-400",
                      viewOnly ? "cursor-not-allowed text-gray-400" : "text-gray-800 hover:bg-gray-50",
                    )}
                  >
                    <Plus className="h-4 w-4" aria-hidden="true" /> Create task
                  </button>
                )}
              </Refusal>
            )}
            {menu}
          </div>
        </div>
        <p className="text-xs text-gray-600">
          {chat?.createdBy && <span title={chat.createdBy}>Started by {chat.createdBy === me ? "you" : personName(chat.createdBy)} · </span>}
          Reads {repos.join(", ") || "no repositories"}
        </p>
      </header>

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

/** A menu item's label, with why it is inert under it while it is refused — read with the item, as its own text. */
function MenuLabel({ label, refusal }: { label: string; refusal: string | null }) {
  if (!refusal) return <span>{label}</span>;
  return (
    <span className="flex flex-col">
      <span>{label}</span>
      <span className="max-w-64 text-xs text-gray-500">{refusal}</span>
    </span>
  );
}

function BackLink() {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  return (
    <Link
      to={projectPath(orgSlug, projectKey, "chat")}
      className="inline-flex h-9 items-center gap-1.5 rounded-lg px-1 text-sm font-medium text-gray-700 hover:text-gray-900"
    >
      <ArrowLeft className="h-4 w-4" aria-hidden="true" /> All chats
    </Link>
  );
}

function TaskLink({ issueKey }: { issueKey: string }) {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  return (
    <Link
      to={taskPath(orgSlug, projectKey, issueKey)}
      title={`Open task ${issueKey}`}
      className="rounded-md bg-blue-100 px-2 text-xs font-semibold leading-6 text-blue-800 hover:underline"
    >
      {issueKey}
    </Link>
  );
}

/** The engine and the model the chat was started on: every reply of it comes from them. */
function ModelBadge({ label }: { label: string }) {
  return (
    <span title="The model this chat answers on" className="rounded-md bg-gray-100 px-2 text-xs font-medium leading-6 text-gray-700">
      {label}
    </span>
  );
}

function EditModeBadge() {
  return <span className="rounded-md bg-amber-100 px-2 text-xs font-semibold leading-6 text-amber-800">Edit mode</span>;
}

/**
 * The chat's ⋯: Export brief, Start phase with brief (a task's chat), Create task from idea (a standalone one, on the
 * task's tab only — the page has its own button), Edit mode for managers and leads, and Delete on the page.
 */
function ChatMenu({
  chat,
  pane,
  busy,
  hasBrief,
  noMessages,
  viewOnly,
  startRefusal,
  onExport,
  onStartPhase,
  onCreateTask,
}: {
  chat: Chat;
  pane: boolean;
  busy: boolean;
  hasBrief: boolean;
  noMessages: boolean;
  /** Why you write nothing in the project's chats — no role in it — or null. */
  viewOnly: string | null;
  /** Why you may not start the chat's task's phase, or null. */
  startRefusal: string | null;
  onExport: () => void;
  onStartPhase: () => void;
  onCreateTask: () => void;
}) {
  const orgSlug = useOrgSlug();
  const navigate = useNavigate();
  const projectKey = useProjectKey();
  const { hasRole } = useAuth();
  const canEdit = hasRole("MANAGER") || hasRole("PROJECT_MANAGER") || hasRole("LEAD");
  const setMode = useSetChatMode();
  const del = useDeleteChat();
  const phone = useShellMode() === "phone";
  const [confirmDelete, setConfirmDelete] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);

  return (
    <>
      <DropdownMenu.Root>
        <DropdownMenu.Trigger asChild>
          <button
            ref={trigger}
            type="button"
            aria-label="More actions"
            className="grid h-[var(--ctrl-h)] w-[var(--ctrl-h)] place-items-center rounded-lg border border-gray-300 bg-surface text-gray-600 hover:bg-gray-50 hover:text-gray-900 data-[state=open]:bg-gray-100"
          >
            <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
          </button>
        </DropdownMenu.Trigger>
        <DropdownMenu.Portal>
          <DropdownMenu.Content align="end" sideOffset={6} collisionPadding={8} className="z-50 w-64 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg">
            <DropdownMenu.Item className={MENU_ITEM} disabled={!hasBrief || busy} onSelect={onExport}>
              <FileDown className="h-4 w-4 text-gray-500" aria-hidden="true" />
              {hasBrief ? "Export brief" : "Export brief (after the agent replies)"}
            </DropdownMenu.Item>
            {chat.taskId ? (
              <DropdownMenu.Item className={cn(MENU_ITEM, "items-start")} disabled={busy || noMessages || !!startRefusal} onSelect={onStartPhase}>
                <Rocket className="mt-0.5 h-4 w-4 shrink-0 text-gray-500" aria-hidden="true" />
                <MenuLabel label="Start phase with brief" refusal={startRefusal} />
              </DropdownMenu.Item>
            ) : (
              !pane && (
                <DropdownMenu.Item className={cn(MENU_ITEM, "items-start")} disabled={busy || noMessages || !!viewOnly} onSelect={onCreateTask}>
                  <Plus className="mt-0.5 h-4 w-4 shrink-0 text-gray-500" aria-hidden="true" />
                  <MenuLabel label="Create task from idea" refusal={viewOnly} />
                </DropdownMenu.Item>
              )
            )}
            {canEdit && (
              <>
                <DropdownMenu.Separator className="my-1 h-px bg-gray-100" />
                <DropdownMenu.CheckboxItem
                  className={cn(MENU_ITEM, "items-start")}
                  checked={chat.editMode}
                  // A chat on Codex or Gemini reads and cannot edit: the item says why in place of what it would do.
                  disabled={setMode.isPending || chat.turnStatus === "RUNNING" || !!chat.editModeRefusal}
                  onCheckedChange={(checked) => setMode.mutate({ chatId: chat.id, editMode: checked === true })}
                >
                  <span className="mt-0.5 grid h-4 w-4 shrink-0 place-items-center rounded border border-gray-400">
                    <DropdownMenu.ItemIndicator>
                      <Check className="h-3 w-3" aria-hidden="true" />
                    </DropdownMenu.ItemIndicator>
                  </span>
                  <span className="flex flex-col">
                    <span>Edit mode</span>
                    <span className="max-w-64 text-xs text-gray-500">
                      {chat.editModeRefusal ?? `The agent may change files in ${chat.repoTargets[0] ?? "the main repository"}`}
                    </span>
                  </span>
                </DropdownMenu.CheckboxItem>
              </>
            )}
            {pane && (
              <>
                <DropdownMenu.Separator className="my-1 h-px bg-gray-100" />
                <DropdownMenu.Item
                  className={cn(MENU_ITEM, "items-start text-red-700 data-[highlighted]:bg-red-50")}
                  disabled={del.isPending || !!viewOnly}
                  onSelect={() => setConfirmDelete(true)}
                >
                  <Trash2 className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                  <MenuLabel label="Delete chat" refusal={viewOnly} />
                </DropdownMenu.Item>
              </>
            )}
          </DropdownMenu.Content>
        </DropdownMenu.Portal>
      </DropdownMenu.Root>

      <Dialog.Root open={confirmDelete} onOpenChange={setConfirmDelete}>
        <Dialog.Portal>
          <Dialog.Overlay className="fixed inset-0 z-50 bg-black/40 dark:bg-black/70" />
          <Dialog.Content
            role="alertdialog"
            onOpenAutoFocus={(event) => {
              event.preventDefault();
              document.getElementById("chat-delete-cancel")?.focus();
            }}
            // Opened from the menu, so there is no trigger to go back to: the ⋯ gets the focus.
            onCloseAutoFocus={(event) => {
              event.preventDefault();
              trigger.current?.focus();
            }}
            className={cn(
              "fixed z-50 flex flex-col gap-3.5 border border-gray-200 bg-surface p-5 shadow-xl focus:outline-none",
              phone ? "inset-x-0 bottom-0 rounded-t-2xl" : "left-1/2 top-1/2 w-[440px] max-w-[calc(100vw-2rem)] -translate-x-1/2 -translate-y-1/2 rounded-2xl",
            )}
          >
            <Dialog.Title className="text-[17px] font-semibold text-gray-900">Delete this chat?</Dialog.Title>
            <Dialog.Description className="text-sm text-gray-600">
              “{chatTitle(chat)}” and its {chat.messages.length} {chat.messages.length === 1 ? "message" : "messages"} go for everyone who
              can see it. This cannot be undone.
            </Dialog.Description>
            <div className={cn("flex gap-2", phone ? "flex-col-reverse" : "justify-end")}>
              <Dialog.Close asChild>
                <button
                  id="chat-delete-cancel"
                  type="button"
                  className={cn("rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-800 hover:bg-gray-50", phone ? "h-12" : "h-9")}
                >
                  Cancel
                </button>
              </Dialog.Close>
              <button
                type="button"
                disabled={del.isPending}
                onClick={() =>
                  del.mutate(chat.id, {
                    onSuccess: () => {
                      setConfirmDelete(false);
                      navigate(projectPath(orgSlug, projectKey, "chat"));
                    },
                  })
                }
                className={cn("rounded-lg bg-red-700 px-4 text-sm font-semibold text-white hover:bg-red-800 disabled:opacity-60 dark:bg-red-600 dark:hover:bg-red-500", phone ? "h-12" : "h-9")}
              >
                Delete
              </button>
            </div>
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  );
}

function MessageBubble({ message, latencySeconds, me }: { message: ChatMessage; latencySeconds?: number; me: string | null }) {
  const time = formatTime(message.createdAt);
  if (message.role === "SYSTEM") {
    return (
      <p className="text-center text-xs text-gray-500">
        {message.content}
        {time && <span className="text-gray-400"> · {time}</span>}
      </p>
    );
  }
  if (message.role === "USER") {
    const who = !message.author || message.author === me ? "You" : personName(message.author);
    return (
      <div className="ml-auto flex max-w-[85%] flex-col items-end gap-1">
        <span className="text-xs font-medium text-gray-600" title={message.author ?? undefined}>
          {who}
          {time && <span className="font-normal text-gray-500"> · {time}</span>}
        </span>
        <pre className="max-w-full whitespace-pre-wrap rounded-2xl rounded-br-md border border-blue-200 bg-blue-50 px-3.5 py-2.5 font-sans text-sm leading-relaxed text-gray-900 [overflow-wrap:anywhere]">
          {message.content}
        </pre>
      </div>
    );
  }
  return (
    <div className="flex flex-col gap-1">
      <span className="text-xs font-medium text-gray-600">
        Agent
        {time && <span className="font-normal text-gray-500"> · {time}</span>}
        {latencySeconds != null && (
          <span className="font-normal text-gray-500" title="Time from your message to this reply">
            {" "}
            · {formatDuration(latencySeconds)}
          </span>
        )}
      </span>
      <div className="min-w-0 rounded-2xl rounded-bl-md border border-gray-200 bg-surface px-4 py-3 [overflow-wrap:anywhere]">
        <Markdown content={message.content} />
      </div>
    </div>
  );
}

const GENERAL = "General";

// Group messages into phase sections. ASSISTANT replies are persisted with a null phase,
// so carry the last seen phase forward — this keeps a question and its answer in the same section
// (Q→A timeline intact) instead of dumping every reply into a separate "General" group.
function groupByPhase(messages: ChatMessage[]): { phase: string; messages: ChatMessage[] }[] {
  const order: string[] = [];
  const map = new Map<string, ChatMessage[]>();
  let last = GENERAL;
  for (const m of messages) {
    const key = m.phase ?? last;
    last = key;
    if (!map.has(key)) {
      map.set(key, []);
      order.push(key);
    }
    map.get(key)!.push(m);
  }
  return order.map((phase) => ({ phase, messages: map.get(phase)! }));
}

/** "⌘↵" on a Mac, "Ctrl ↵" elsewhere — the keys that send the message. */
function sendShortcut(): string {
  if (typeof navigator === "undefined") return "Ctrl ↵";
  return /mac|iphone|ipad/i.test(navigator.platform || navigator.userAgent) ? "⌘↵" : "Ctrl ↵";
}

function formatTime(iso: string | null): string {
  if (!iso) return "";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return "";
  return d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
}

function formatDuration(seconds: number): string {
  if (seconds < 60) return `${Math.round(seconds)}s`;
  const m = Math.floor(seconds / 60);
  const s = Math.round(seconds % 60);
  return `${m}m ${s}s`;
}
