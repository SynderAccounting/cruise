import { personName } from "@/shared/people";
import type { ChatSummary } from "./api";

/** A chat's title without the "ACME-1478: " a task's chat starts with — the task's key stands next to it already. */
export function chatTitle(chat: { title: string; issueKey: string | null }): string {
  const prefix = chat.issueKey ? `${chat.issueKey}:` : null;
  if (prefix && chat.title.startsWith(prefix)) return chat.title.slice(prefix.length).trim() || chat.title;
  return chat.title;
}

export { personName };

/** "core" for one repository, "3 repositories" for more, "No repositories" for none. */
export function reposLabel(repos: string[]): string {
  if (repos.length === 0) return "No repositories";
  return repos.length === 1 ? repos[0] : `${repos.length} repositories`;
}

/** When a chat last changed, short: the time today, the day this year, the date before that. */
export function shortWhen(iso: string | null, now: Date = new Date()): string {
  if (!iso) return "";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return "";
  if (d.toDateString() === now.toDateString()) return d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  if (d.getFullYear() === now.getFullYear()) return d.toLocaleDateString([], { month: "short", day: "numeric" });
  return d.toLocaleDateString([], { month: "short", day: "numeric", year: "numeric" });
}

export type ChatFilter = "all" | "mine" | "tasks" | "standalone";

/** Whether [chat] is shown under [filter] and matches what was typed: its title, task key, author or a repository. */
export function chatMatches(chat: ChatSummary, filter: ChatFilter, query: string, me: string | null): boolean {
  if (filter === "mine" && (!me || chat.createdBy?.toLowerCase() !== me.toLowerCase())) return false;
  if (filter === "tasks" && !chat.taskId) return false;
  if (filter === "standalone" && chat.taskId) return false;
  const wanted = query.trim().toLowerCase();
  if (wanted === "") return true;
  return [chat.title, chat.issueKey ?? "", chat.createdBy ?? "", personName(chat.createdBy), ...chat.repoTargets].some((text) =>
    text.toLowerCase().includes(wanted),
  );
}
