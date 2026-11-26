import { useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { Search } from "lucide-react";
import { LOCAL_SESSIONS_REASON, useLocalSessions } from "@/features/organization/hooks";
import { useDeliveryRefusal } from "@/features/delivery/hooks";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { chatPath, useProjectKey } from "@/shared/routes";
import { Skeleton } from "@/shared/ui/Skeleton";
import { cn } from "@/shared/ui/utils";
import type { ChatSummary } from "./api";
import { chatMatches, chatTitle, personName, reposLabel, shortWhen, type ChatFilter } from "./format";
import { useChats } from "./hooks";
import { NewChatDialog } from "./NewChatDialog";

const FILTERS: { value: ChatFilter; label: string }[] = [
  { value: "all", label: "All" },
  { value: "mine", label: "Mine" },
  { value: "tasks", label: "Tasks" },
  { value: "standalone", label: "Standalone" },
];

/**
 * The project's chats, newest first, as the left pane of the page (the whole page on a phone): New, a search over title,
 * task, author and repositories, and All / Mine / Tasks / Standalone. A row says whose it is, what it reads and whether its
 * agent is thinking or its last reply failed; [activeId] is the open one.
 */
export function ChatList({ activeId }: { activeId?: string }) {
  const { data: chats, isLoading } = useChats();
  const { available } = useLocalSessions();
  const viewOnly = useDeliveryRefusal();
  const me = useAuth((s) => s.user?.email ?? null);
  const [filter, setFilter] = useState<ChatFilter>("all");
  const [query, setQuery] = useState("");

  const shown = useMemo(() => (chats ?? []).filter((chat) => chatMatches(chat, filter, query, me)), [chats, filter, query, me]);
  const narrowed = filter !== "all" || query.trim() !== "";

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <div className="flex flex-col gap-3 border-b border-gray-200 p-4">
        <div className="flex items-center justify-between gap-3">
          <h1 className="text-xl font-bold text-gray-900">Chat</h1>
          <NewChatDialog />
        </div>
        {!available && <p className="text-xs text-gray-600">{LOCAL_SESSIONS_REASON}</p>}
        {viewOnly && <p className="text-xs text-gray-600">{viewOnly}</p>}
        <label className="relative block">
          <span className="sr-only">Search chats</span>
          <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-gray-500" aria-hidden="true" />
          <input
            type="search"
            className="input h-[var(--ctrl-h)] pl-9"
            placeholder="Search chats"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
        </label>
        <div role="group" aria-label="Show" className="flex gap-0.5 self-start rounded-lg bg-gray-100 p-0.5">
          {FILTERS.map((f) => (
            <button
              key={f.value}
              type="button"
              aria-pressed={filter === f.value}
              onClick={() => setFilter(f.value)}
              className={cn(
                "h-[calc(var(--ctrl-h)-6px)] rounded-md px-2.5 text-[13px] font-medium text-gray-600 hover:text-gray-900",
                filter === f.value && "bg-surface font-semibold text-gray-900 shadow-sm ring-1 ring-gray-300",
              )}
            >
              {f.label}
            </button>
          ))}
        </div>
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto">
        {isLoading ? (
          <ListSkeleton />
        ) : (chats ?? []).length === 0 ? (
          <p className="p-6 text-center text-sm text-gray-600">
            No chats yet. Start one with New. A chat you start here is yours alone; a task's is open to everyone on the task.
          </p>
        ) : shown.length === 0 ? (
          <div className="flex flex-col items-center gap-2 p-6 text-center text-sm text-gray-600">
            <p>Nothing matches{query.trim() ? ` “${query.trim()}”` : " this filter"}.</p>
            {narrowed && (
              <button
                type="button"
                onClick={() => {
                  setQuery("");
                  setFilter("all");
                }}
                className="font-medium text-blue-700 hover:underline"
              >
                Show all chats
              </button>
            )}
          </div>
        ) : (
          <ul aria-label="Chats">
            {shown.map((chat) => (
              <li key={chat.id}>
                <ChatRow chat={chat} active={chat.id === activeId} mine={!!me && chat.createdBy?.toLowerCase() === me.toLowerCase()} />
              </li>
            ))}
          </ul>
        )}
      </div>
    </div>
  );
}

function ChatRow({ chat, active, mine }: { chat: ChatSummary; active: boolean; mine: boolean }) {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  const who = mine ? "You" : personName(chat.createdBy);
  return (
    <Link
      to={chatPath(orgSlug, projectKey, chat.id)}
      aria-current={active ? "page" : undefined}
      className={cn(
        "flex flex-col gap-1 border-b border-gray-100 px-4 py-3 text-inherit hover:bg-gray-50",
        active && "bg-blue-50 shadow-[inset_3px_0_0_var(--color-blue-600)] hover:bg-blue-50",
      )}
    >
      <span className="flex items-center gap-2">
        <span className="min-w-0 flex-1 truncate text-sm font-semibold text-gray-900">{chatTitle(chat)}</span>
        <span className="shrink-0 text-xs text-gray-500">{shortWhen(chat.updatedAt)}</span>
      </span>
      <span className="flex min-w-0 items-center gap-1.5 text-xs text-gray-600">
        {chat.issueKey ? (
          <span className="shrink-0 rounded bg-blue-100 px-1.5 font-semibold leading-5 text-blue-800">{chat.issueKey}</span>
        ) : (
          <span className="shrink-0 rounded bg-gray-100 px-1.5 font-medium leading-5 text-gray-700">{chat.taskId ? "Task" : "Standalone"}</span>
        )}
        {chat.turnStatus === "RUNNING" && (
          <span className="inline-flex shrink-0 items-center gap-1 font-semibold text-blue-700">
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-blue-600" aria-hidden="true" />
            Thinking
          </span>
        )}
        {chat.turnStatus === "FAILED" && (
          <span className="shrink-0 rounded bg-red-100 px-1.5 font-semibold leading-5 text-red-800">Last reply failed</span>
        )}
        <span className="min-w-0 truncate" title={chat.createdBy ?? undefined}>
          {who} · {reposLabel(chat.repoTargets)} · {chat.messageCount} {chat.messageCount === 1 ? "message" : "messages"}
        </span>
      </span>
    </Link>
  );
}

function ListSkeleton() {
  return (
    <div aria-hidden="true">
      {Array.from({ length: 6 }).map((_, i) => (
        <div key={i} className="flex flex-col gap-2 border-b border-gray-100 px-4 py-3.5">
          <Skeleton className="h-4 w-3/4" />
          <Skeleton className="h-3 w-1/2" />
        </div>
      ))}
    </div>
  );
}
