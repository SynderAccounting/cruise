import { memo, useEffect, useState } from "react";
import { Markdown } from "@/shared/ui/Markdown";
import type { ChatMessage } from "./api";
import { personName } from "./format";

/**
 * One message of a chat: a person's question, the agent's reply in Markdown, or a line of the system's. Drawn again only
 * when the message, its reply latency or the reader changes — a polled chat hands back the same message objects, so a
 * streamed chunk or a new message redraws none of the others.
 */
export const MessageBubble = memo(function MessageBubble({
  message,
  latencySeconds,
  me,
}: {
  message: ChatMessage;
  latencySeconds?: number;
  me: string | null;
}) {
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
});

/**
 * " · 12s": the time since [since], ticking once a second while it is shown — only this ticks, not the chat around it.
 * Inside a live region its caller hides it from screen readers, which would read it out every second.
 */
export function Elapsed({ since }: { since: string }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, []);
  return <> · {formatDuration(Math.max(0, (now - new Date(since).getTime()) / 1000))}</>;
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
