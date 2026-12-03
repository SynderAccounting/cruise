import type { AuditLogEntry } from "./AuditTable";
import { currentAction, formatAction, formatModule } from "./labels";

/** What a row was done to: a task, by its key, or else the part of the portal (its module). */
export interface FeedTarget {
  issueKey: string | null;
  label: string;
}

/** One line of the feed: one row, or several in a row by the same person on the same thing within [FOLD_GAP_MS]. */
export interface FeedGroup {
  id: string;
  username: string;
  target: FeedTarget;
  /** Newest first, as the log reads. */
  rows: AuditLogEntry[];
  newest: Date;
  oldest: Date;
  failed: number;
}

/** A day of the feed (the reader's own calendar day), with what it holds. */
export interface FeedDay {
  key: string;
  date: Date;
  groups: FeedGroup[];
  actions: number;
  people: number;
  tasks: number;
  failed: number;
}

/** How far apart two rows of one person on one thing may be and still fold into one line. */
export const FOLD_GAP_MS = 10 * 60_000;

const ISSUE_KEY = /\b[A-Z][A-Z0-9]+-\d+\b/;

export function targetOf(row: AuditLogEntry): FeedTarget {
  const issueKey = row.context?.issueKey ?? row.summary?.match(ISSUE_KEY)?.[0] ?? null;
  return issueKey ? { issueKey, label: issueKey } : { issueKey: null, label: formatModule(row.module) };
}

function dayKey(date: Date): string {
  return `${date.getFullYear()}-${date.getMonth() + 1}-${date.getDate()}`;
}

/**
 * The feed of [rows] (newest first, as `/api/audit` answers): by day, and within a day by person and thing — rows next to
 * each other by the same person on the same task (or the same part of the portal), each within [FOLD_GAP_MS] of the next,
 * make one line.
 */
export function buildFeed(rows: AuditLogEntry[]): FeedDay[] {
  const days: FeedDay[] = [];
  let group: FeedGroup | null = null;
  for (const row of rows) {
    const at = new Date(row.timestamp);
    const key = dayKey(at);
    let day = days[days.length - 1];
    if (!day || day.key !== key) {
      day = { key, date: at, groups: [], actions: 0, people: 0, tasks: 0, failed: 0 };
      days.push(day);
      group = null;
    }
    const target = targetOf(row);
    const failed = row.outcome !== "SUCCESS";
    if (group && group.username === row.username && group.target.label === target.label && group.oldest.getTime() - at.getTime() <= FOLD_GAP_MS) {
      group.rows.push(row);
      group.oldest = at;
      if (failed) group.failed++;
    } else {
      group = { id: row.id, username: row.username, target, rows: [row], newest: at, oldest: at, failed: failed ? 1 : 0 };
      day.groups.push(group);
    }
    day.actions++;
    if (failed) day.failed++;
  }
  for (const day of days) {
    day.people = new Set(day.groups.map((g) => g.username)).size;
    day.tasks = new Set(day.groups.flatMap((g) => (g.target.issueKey ? [g.target.issueKey] : []))).size;
  }
  return days;
}

/** [text] as a pattern that matches it literally: every character a pattern gives a meaning to is escaped. */
function escapeRegExp(text: string): string {
  return text.replace(/[.*+?^${}()|[\]\\-]/g, "\\$&");
}

/** "Update phases" — an action as a short sentence, not a title. */
export function actionLabel(action: string): string {
  const label = formatAction(action);
  return label.charAt(0) + label.slice(1).toLowerCase();
}

/**
 * A row's summary without what the line says already: the task's key ("ACME-1478: started DESIGN" → "started DESIGN") and the
 * words it repeats of the action ("Set setting" + "Set delivery.x on the project level" → "delivery.x on the project level").
 */
export function cleanSummary(row: AuditLogEntry, target: FeedTarget): string | null {
  let rest = row.summary?.trim() ?? "";
  if (target.issueKey) {
    // Matched as it is spelled: a key is whatever its tracker gave, and a "(", "[" or "+" in it is no pattern.
    const key = escapeRegExp(target.issueKey);
    rest = rest
      .replace(new RegExp(`^${key}\\s*[:—-]?\\s*`), "")
      .replace(new RegExp(`\\s+${key}(?=[\\s:]|$)`, "g"), "")
      .trim();
  }
  const actionWords = actionLabel(row.action).toLowerCase().split(/\s+/);
  const words = rest.split(/\s+/);
  let same = 0;
  const bare = (word: string) => word.toLowerCase().replace(/[:,.—-]+$/, "");
  while (same < actionWords.length && same < words.length - 1 && bare(words[same]) === actionWords[same]) same++;
  // "request changes: all repositories" keeps "all repositories", not ": all repositories".
  rest = words.slice(same).join(" ").replace(/^[:—-]\s*/, "").trim();
  return rest === "" ? null : rest;
}

/**
 * What a line says was done: one row's action and summary, or several rows' actions in the order they were taken, each with
 * how many times ("Create task · Update phases ×6 · Set phase skills ×5"). An action's rows under an old name of it count
 * with the rest of its rows.
 */
export function describe(group: FeedGroup): string {
  if (group.rows.length === 1) {
    const row = group.rows[0];
    const summary = cleanSummary(row, group.target);
    return summary ? `${actionLabel(row.action)}: ${summary}` : actionLabel(row.action);
  }
  const counts = new Map<string, number>();
  for (const row of [...group.rows].reverse()) {
    const action = currentAction(row.action);
    counts.set(action, (counts.get(action) ?? 0) + 1);
  }
  return [...counts].map(([action, n]) => (n > 1 ? `${actionLabel(action)} ×${n}` : actionLabel(action))).join(" · ");
}

/** "16:53", or "16:03–16:51" for a line of several rows. */
export function timeRange(group: FeedGroup): string {
  const time = (d: Date) => d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  const from = time(group.oldest);
  const to = time(group.newest);
  return from === to ? to : `${from}–${to}`;
}

/** "Today", "Yesterday", or "Thursday, 6 November" (with the year when it is not this one). */
export function dayLabel(date: Date, now: Date = new Date()): string {
  const yesterday = new Date(now);
  yesterday.setDate(now.getDate() - 1);
  if (dayKey(date) === dayKey(now)) return "Today";
  if (dayKey(date) === dayKey(yesterday)) return "Yesterday";
  return date.toLocaleDateString([], {
    weekday: "long",
    day: "numeric",
    month: "long",
    ...(date.getFullYear() === now.getFullYear() ? {} : { year: "numeric" }),
  });
}

/** The rows as CSV: when, who, action, module, task, summary, outcome — a header line first. */
export function toCsv(rows: AuditLogEntry[]): string {
  const cell = (value: string | null | undefined) => {
    // A cell a spreadsheet would run as a formula (a title starting with "=") is kept as text.
    const text = /^[=+\-@]/.test(value ?? "") ? `'${value}` : (value ?? "");
    return /[",\n\r]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text;
  };
  const lines = rows.map((row) =>
    [row.timestamp, row.username, row.action, row.module, targetOf(row).issueKey, row.summary, row.outcome].map(cell).join(","),
  );
  return ["time,person,action,module,task,summary,outcome", ...lines].join("\n");
}
