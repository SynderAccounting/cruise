import { useMemo } from "react";
import { cn } from "@/shared/ui/utils";
import type { Chat, ChatMessage } from "./api";
import { Elapsed, MessageBubble } from "./MessageBubble";

const GENERAL = "General";

/**
 * A chat's messages, grouped by phase, with the agent's reply as it is written: "thinking" until its first words, then
 * the words ([live]). With none yet, what to ask. [pane] is the Chat page's pane, the task's Chat tab otherwise.
 */
export function ChatConversation({ chat, live, pane, me }: { chat: Chat | null | undefined; live: string; pane: boolean; me: string | null }) {
  const msgs = useMemo(() => chat?.messages ?? [], [chat?.messages]);
  const grouped = useMemo(() => groupByPhase(msgs), [msgs]);
  const latencyById = useMemo(() => latencies(msgs), [msgs]);
  const running = chat?.turnStatus === "RUNNING";
  const repos = chat?.repoTargets ?? [];
  // While a turn runs, count from the last (just-sent) message so the wait is visible and survives reloads.
  const lastCreatedAt = msgs.length ? msgs[msgs.length - 1].createdAt : null;
  const since = running ? lastCreatedAt : null;

  return (
    <>
      {msgs.length === 0 && live === "" && !running && (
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
            {since && (
              <span aria-hidden="true">
                <Elapsed since={since} />
              </span>
            )}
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
            Agent · writing{since && <Elapsed since={since} />}
          </span>
          <div className="rounded-2xl rounded-bl-md border border-blue-200 bg-surface px-4 py-3">
            <pre className="whitespace-pre-wrap font-sans text-sm leading-relaxed text-gray-800 [overflow-wrap:anywhere]">{live}</pre>
          </div>
        </div>
      )}
    </>
  );
}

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

/** Reply latency: the gap from the message before each ASSISTANT reply (normally the person's question), by reply id. */
function latencies(msgs: ChatMessage[]): Map<string, number> {
  const map = new Map<string, number>();
  for (let i = 1; i < msgs.length; i++) {
    const m = msgs[i];
    const prev = msgs[i - 1];
    if (m.role !== "ASSISTANT" || !m.createdAt || !prev.createdAt) continue;
    const secs = (new Date(m.createdAt).getTime() - new Date(prev.createdAt).getTime()) / 1000;
    if (Number.isFinite(secs) && secs >= 0) map.set(m.id, secs);
  }
  return map;
}
