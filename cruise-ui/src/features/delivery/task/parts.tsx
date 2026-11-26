import { ExternalLink } from "lucide-react";
import type { DeliveryTask, ExternalRunInfo, TaskLink } from "../api";
import { cn } from "@/shared/ui/utils";
import { Tooltip } from "@/shared/ui/Tooltip";
import { formatDuration, isHandingOver, isPreparing, statusColors, statusLabels } from "./model";

/** Where a task came from — Jira, Slack, GitHub or Cruise itself — and, for one with no Jira issue, that it reports to no tracker. */
export function SourceBadge({ task }: { task: DeliveryTask }) {
  const label = task.source === "SLACK" ? "Slack" : task.source === "CRUISE" ? "Cruise" : task.source === "GITHUB" ? "GitHub" : "Jira";
  const tone =
    task.source === "SLACK"
      ? "bg-violet-100 text-violet-700"
      : task.source === "CRUISE"
        ? "bg-emerald-100 text-emerald-700"
        : task.source === "GITHUB"
          ? "bg-slate-800 text-white"
          : "bg-sky-100 text-sky-700";
  const title =
    task.source === "GITHUB"
      ? "Source: GitHub · the task is a GitHub issue"
      : task.tracker === "NONE"
        ? `Source: ${label} · no Jira issue — the task lives in Cruise`
        : `Source: ${label}`;
  return (
    <span className={cn("shrink-0 rounded px-1.5 py-0.5 text-[10px] font-medium", tone)} title={title}>
      {label}
    </span>
  );
}

/**
 * The task's key: a Jira link, plain text for one made in Cruise, or plain text with a small chip linking to its
 * GitHub issue — its own key is Cruise's, never a Jira one, so it never links to Jira.
 */
export function TaskKeyLabel({ task, jiraHref, className }: { task: DeliveryTask; jiraHref: string | undefined; className: string }) {
  if (task.tracker === "JIRA") {
    return (
      <a
        href={jiraHref}
        target="_blank"
        rel="noopener noreferrer"
        onClick={(e) => e.stopPropagation()}
        className={cn(className, "text-blue-700 hover:underline")}
      >
        {task.issueKey}
      </a>
    );
  }
  const primary = task.tracker === "GITHUB" ? (task.links.find((l) => l.primary) ?? null) : null;
  return (
    <span className="inline-flex shrink-0 items-center gap-1.5">
      <span className={cn(className, "text-gray-900")}>{task.issueKey}</span>
      {primary && <GithubIssueChip link={primary} />}
    </span>
  );
}

/** The small chip after a GitHub task's key — its issue, opening on GitHub. */
export function GithubIssueChip({ link }: { link: TaskLink }) {
  const title = `GitHub issue ${link.externalId}${link.state === "CLOSED" ? " (closed)" : link.state === "GONE" ? " (deleted)" : ""}`;
  const classes =
    "inline-flex items-center gap-0.5 rounded bg-gray-100 px-1.5 py-0.5 font-mono text-[10px] text-gray-600 hover:bg-gray-200 hover:text-gray-800";
  const content = (
    <>
      {link.externalId}
      <ExternalLink className="h-2.5 w-2.5" />
    </>
  );
  return link.url ? (
    <a href={link.url} target="_blank" rel="noopener noreferrer" onClick={(e) => e.stopPropagation()} title={title} className={classes}>
      {content}
    </a>
  ) : (
    <span title={title} className={classes}>
      {content}
    </span>
  );
}

/**
 * The phase status pill of the list. While the portal prepares a start it has accepted, the task is RUNNING but no session
 * runs yet, so the pill says "Preparing…" instead of "Running".
 */
export function StatusPill({
  task,
  className,
}: {
  task: Pick<DeliveryTask, "phaseStatus" | "preparingSince" | "jiraHandover">;
  className?: string;
}) {
  const preparingSince = isPreparing(task) ? task.preparingSince : null;
  const handingOver = isHandingOver(task);
  const qaSkipped = task.jiraHandover?.qaSkipped === true;
  return (
    <span
      className={cn("rounded-full px-2 py-0.5 text-xs font-medium", statusColors[task.phaseStatus], className)}
      title={
        handingOver
          ? qaSkipped
            ? "The review is approved and this task skips QA. Migration config is being worked out from the pull requests; the task closes once it is on the Jira issue. Stop cancels it."
            : "The review is approved. The QA hand-over fields are being worked out from the ticket and the pull requests; the task moves to QA once they are on the Jira issue. Stop cancels it."
          : preparingSince
            ? `Start accepted at ${new Date(preparingSince).toLocaleTimeString()}. The portal is reading Jira and preparing the workspaces; the agent session starts once they are ready. Stop cancels it.`
            : undefined
      }
    >
      {handingOver ? (qaSkipped ? "Handing over to release" : "Handing over to QA") : preparingSince ? "Preparing…" : statusLabels[task.phaseStatus]}
    </span>
  );
}

/**
 * "idle Xm" pill for a RUNNING phase/fix — time since the session last produced output
 * (task: lastActivityAt, fix: updatedAt). Green < 5m, amber < 15m, red ≥ 15m so a stalled
 * job is obvious before the idle-watchdog (default 20m timeout) steps in. Recomputes on each
 * refetch (task detail every 10s, list every 30s), matching the "running Xm" durations.
 */
export function IdleBadge({ since }: { since: string | null }) {
  if (!since) return null;
  const ms = Date.now() - new Date(since).getTime();
  if (ms < 0) return null;
  const min = ms / 60_000;
  const color =
    min >= 15 ? "bg-red-100 text-red-700" : min >= 5 ? "bg-amber-100 text-amber-700" : "bg-green-100 text-green-700";
  return (
    <span
      className={cn("px-2 py-0.5 rounded-full text-xs font-medium", color)}
      title="Time since the running session last produced output. If this keeps climbing, the session is stalled — the idle-watchdog restarts it after the idle timeout (default 20 min)."
    >
      idle {formatDuration(since, new Date().toISOString()) ?? "0s"}
    </span>
  );
}

/**
 * Who ran (or is running) this task's phase outside the portal. The chip used to say only "external",
 * only while IMPLEMENT was RUNNING, and only ever that word — so "queued and nobody took it" looked
 * identical to "an agent is working", and once the work landed the attribution vanished entirely.
 */
export function ExternalRunChip({ run }: { run: ExternalRunInfo }) {
  const what =
    run.kind === "REVIEW_REWORK"
      ? run.source === "CI"
        ? "CI fix"
        : run.source === "OPERATOR" || run.source === "BRIEF"
          ? "requested change"
          : "review rework"
      : run.kind.toLowerCase();
  const claimed = run.state === "CLAIMED";
  const queued = run.state === "PENDING";
  // A review round is always a change to what is there, so only a phase run's mode is worth a word on the chip.
  const modeLabel =
    run.mode === "FULL_REWORK" ? "full rework" : run.mode === "REQUEST_CHANGES" && run.kind !== "REVIEW_REWORK" ? "changes" : null;
  const label = ["external", modeLabel, queued ? "queued" : run.agent].filter(Boolean).join(" · ");
  const tone = queued
    ? "bg-amber-100 text-amber-800"
    : claimed
      ? "bg-blue-100 text-blue-700"
      : run.state === "COMPLETED"
        ? "bg-gray-100 text-gray-500"
        : "bg-red-100 text-red-700";
  const detail = queued
    ? `The ${what} is queued for an external agent${run.requiredAgent ? ` — only "${run.requiredAgent}" may take it` : ""}. Nobody has claimed it yet.`
    : claimed
      ? `${run.agent ?? "An external agent"} is doing the ${what} right now${run.attempt > 1 ? ` (attempt ${run.attempt})` : ""}.`
      : run.state === "COMPLETED"
        ? `${run.agent ?? "An external agent"} did the ${what}.`
        : `The external ${what} ended as ${run.state.toLowerCase()}${run.agent ? ` (${run.agent})` : ""}.`;
  return (
    <Tooltip content={detail} side="bottom">
      <span className={cn("rounded px-1.5 py-0.5 text-[10px] font-medium", tone)}>{label}</span>
    </Tooltip>
  );
}

/** The main button's green: green-700 in both themes, 5:1 with white — the palette's green-700 turns into a text colour in dark. */
export const GO_BUTTON = "border-[#15803d] bg-[#15803d] text-white hover:bg-[#166534] hover:border-[#166534]";
/** A run button: blue-600 with white in both themes. */
export const RUN_BUTTON = "border-blue-600 bg-blue-600 text-white hover:bg-blue-700 dark:hover:bg-blue-500";
/** A secondary button. */
export const PLAIN_BUTTON = "border-border-strong bg-surface text-fg-2 hover:bg-sunken";
/** Stop and Delete. */
export const DANGER_BUTTON = "border-border-strong bg-surface text-red-700 hover:bg-red-50";
