import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { ArrowLeft, Plus } from "lucide-react";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { projectPath, taskPath, useProjectKey } from "@/shared/routes";
import type { Chat } from "./api";
import { chatModelLabel } from "./chatModel";
import { chatTitle, personName } from "./format";

/**
 * The top of the Chat page's pane: back to all chats on a narrow page, the title, the task or "Standalone", the model,
 * Edit mode, Create task for a standalone chat and the ⋯ [menu]; under them who started it and what it reads.
 */
export function ChatPaneHeader({
  chat,
  me,
  viewOnly,
  busy,
  onCreateTask,
  menu,
}: {
  chat: Chat;
  me: string | null;
  viewOnly: string | null;
  /** A turn runs, or an action on the chat is under way. */
  busy: boolean;
  onCreateTask: () => void;
  menu: ReactNode;
}) {
  const modelLabel = chatModelLabel(chat.engineName, chat.model);
  const noMessages = chat.messages.length === 0;
  return (
    <header className="flex flex-col gap-1.5 border-b border-gray-200 px-4 py-3 tablet:px-5">
      <div className="-ml-1 @3xl:hidden">
        <BackLink />
      </div>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        <h2 className="line-clamp-2 min-w-0 flex-[1_1_240px] text-[17px] font-semibold leading-6 text-gray-900">{chatTitle(chat)}</h2>
        <div className="flex shrink-0 items-center gap-2">
          {chat.issueKey ? (
            <TaskLink issueKey={chat.issueKey} />
          ) : (
            <span className="rounded-md bg-gray-100 px-2 text-xs font-medium leading-6 text-gray-700">{chat.taskId ? "Task" : "Standalone"}</span>
          )}
          {modelLabel && <ModelBadge label={modelLabel} />}
          {chat.editMode && <EditModeBadge />}
          {!chat.taskId && (
            <Refusal reason={viewOnly} side="bottom">
              {(refused) => (
                <button
                  type="button"
                  {...refused}
                  onClick={() => !viewOnly && onCreateTask()}
                  disabled={!viewOnly && (busy || noMessages)}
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
        {chat.createdBy && <span title={chat.createdBy}>Started by {chat.createdBy === me ? "you" : personName(chat.createdBy)} · </span>}
        Reads {chat.repoTargets.join(", ") || "no repositories"}
      </p>
    </header>
  );
}

export function BackLink() {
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
export function ModelBadge({ label }: { label: string }) {
  return (
    <span title="The model this chat answers on" className="rounded-md bg-gray-100 px-2 text-xs font-medium leading-6 text-gray-700">
      {label}
    </span>
  );
}

export function EditModeBadge() {
  return <span className="rounded-md bg-amber-100 px-2 text-xs font-semibold leading-6 text-amber-800">Edit mode</span>;
}
