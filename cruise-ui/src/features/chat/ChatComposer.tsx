import type { FormEvent, RefObject } from "react";
import { AlertTriangle, Lock, PencilLine, Send } from "lucide-react";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import { LOCAL_SESSIONS_REASON, useLocalSessions } from "@/features/organization/hooks";
import type { Chat, ChatModels } from "./api";
import { ChatModelSelect } from "./ChatModelSelect";
import type { ChatModelChoice } from "./chatModel";

/** A task's chat its first message starts: the models it may start on, and the one chosen. */
export interface ChatStartChoice {
  models: ChatModels;
  choice: ChatModelChoice | null;
  onChoice: (choice: ChatModelChoice) => void;
}

/**
 * The box a message to the agent is written in, with Send, whether the agent reads or edits, the model a task's chat
 * starts on ([start]) and why the person may write nothing ([viewOnly]). [id] makes its elements' ids: the chat's id, else
 * the task's. Where the organization runs no local sessions, it says so instead.
 */
export function ChatComposer({
  id,
  chat,
  pane,
  viewOnly,
  draft,
  onDraft,
  onSend,
  box,
  start,
}: {
  id: string;
  chat: Chat | null | undefined;
  pane: boolean;
  viewOnly: string | null;
  draft: string;
  onDraft: (draft: string) => void;
  onSend: () => void;
  box: RefObject<HTMLTextAreaElement | null>;
  start: ChatStartChoice | null;
}) {
  const { available: localSessions } = useLocalSessions();
  const running = chat?.turnStatus === "RUNNING";
  const failed = chat?.turnStatus === "FAILED";
  const repos = chat?.repoTargets ?? [];
  const submit = (event: FormEvent) => {
    event.preventDefault();
    onSend();
  };

  return localSessions ? (
    <form onSubmit={submit} className="@container flex flex-col gap-2">
      {failed && !running && (
        <p role="status" className="flex items-start gap-2 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          The agent's last reply failed. Send your message again.
        </p>
      )}
      {viewOnly && (
        <p id={`chat-refused-${id}`} className="flex items-start gap-2 text-sm text-gray-600">
          <Lock className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          {viewOnly}
        </p>
      )}
      <label htmlFor={`chat-box-${id}`} className="sr-only">
        Message the agent
      </label>
      <textarea
        id={`chat-box-${id}`}
        ref={box}
        className={cn("input resize-none", pane ? "min-h-[72px]" : "min-h-[88px] resize-y")}
        placeholder={running ? "Waiting for the agent…" : "Ask the agent…"}
        value={draft}
        disabled={running || !!viewOnly}
        aria-describedby={viewOnly ? `chat-refused-${id}` : undefined}
        onChange={(e) => onDraft(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) onSend();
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
          {start && start.models.engines.length > 0 && (
            <span className="flex min-w-0 items-center gap-2">
              <label
                htmlFor={`chat-model-${id}`}
                title="The model this chat will answer on"
                className="sr-only text-xs text-gray-600 @xl:not-sr-only"
              >
                Model
              </label>
              <ChatModelSelect
                id={`chat-model-${id}`}
                models={start.models}
                value={start.choice}
                onChange={start.onChoice}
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
                // A refusal keeps Send focusable, its reason the tooltip; onSend sends nothing then.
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
}

/** "⌘↵" on a Mac, "Ctrl ↵" elsewhere — the keys that send the message. */
function sendShortcut(): string {
  if (typeof navigator === "undefined") return "Ctrl ↵";
  return /mac|iphone|ipad/i.test(navigator.platform || navigator.userAgent) ? "⌘↵" : "Ctrl ↵";
}
