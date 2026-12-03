import type { DeliveryTaskResponse, RepoTargetInfo } from "../api/types.js";
import { qaHandoverFailed } from "../delivery/qaHandover.js";
import { betweenRepos, externalPhase, preparing, scopeSize } from "../delivery/rules.js";

/**
 * "IMPLEMENT · RUNNING · repo 2 of 3", "IMPLEMENT · RUNNING · preparing" while the portal prepares a start, or
 * "IMPLEMENT · repo 1 of 3 finished" between two repositories. Only the position is shown: the API's repository order
 * is not the order the sessions run in, and the log's "=== SESSION START: <repo>" line names the repository anyway. An
 * external agent's run has no position, nor has a start being prepared: its log line names the repositories.
 */
export function phaseLine(task: DeliveryTaskResponse): string {
  const total = scopeSize(task);
  if (betweenRepos(task)) return `${task.phase} · repo ${task.currentRepoIndex + 1} of ${total} finished`;
  if (preparing(task)) return `${task.phase} · RUNNING · preparing`;
  const position = task.phaseStatus === "RUNNING" && total > 1 && !externalPhase(task) ? ` · repo ${task.currentRepoIndex + 1} of ${total}` : "";
  return `${task.phase} · ${task.phaseStatus}${position}`;
}

function externalLine(task: DeliveryTaskResponse): string | null {
  const run = task.externalRun;
  if (!run) return null;
  const agent = run.agent ? ` by ${run.agent}` : "";
  const attempt = run.attempt > 1 ? ` · attempt ${run.attempt}` : "";
  return `external ${run.kind} · ${run.state}${agent}${attempt}`;
}

function repoEvents(before: RepoTargetInfo | undefined, after: RepoTargetInfo): string[] {
  const name = after.repo;
  if (!before) return [`${name} · added to the task`];
  const events: string[] = [];
  if (!before.prUrl && after.prUrl) events.push(`${name} · PR opened ${after.prUrl}`);
  if (before.prUrl && after.prUrl && before.prUrl !== after.prUrl) events.push(`${name} · PR replaced by ${after.prUrl}`);
  // The review monitor fills OPEN up to ten minutes after the URL appears; only a known state changing, or a PR
  // first seen merged or closed, is news.
  if (after.prState && after.prState !== before.prState && (before.prState || after.prState !== "OPEN")) events.push(`${name} · PR ${after.prState}`);
  if (after.prCiState && after.prCiState !== before.prCiState) events.push(`${name} · CI ${after.prCiState}`);
  if (after.approvalCount !== before.approvalCount || after.humanApprovalCount !== before.humanApprovalCount) {
    events.push(`${name} · approvals ${after.approvalCount} (${after.humanApprovalCount} human)`);
  }
  if (after.prConflicts === true && before.prConflicts !== true) events.push(`${name} · conflicts with the base branch`);
  if (after.prConflicts === false && before.prConflicts === true) events.push(`${name} · conflicts resolved`);
  const threads = after.prUnresolvedThreads;
  // Likewise the monitor's first count of a PR without threads (null to 0).
  const firstFill = before.prUnresolvedThreads === null && threads === 0;
  if (threads !== null && threads !== before.prUnresolvedThreads && !firstFill) events.push(`${name} · unresolved threads ${threads}`);
  return events;
}

/** The problems a task's card shows, by label: the text of each while the task has it, else null. */
const PROBLEMS: Array<[label: string, text: (task: DeliveryTaskResponse) => string | null]> = [
  ["GitHub token", (task) => task.githubTokenError],
  ["Jira transition", (task) => task.jiraTransitionError],
  ["Rework", (task) => task.reworkWarning],
  // Kept while the phase waits after a hand-over that could not finish; another attempt, or the task moving on, clears it.
  ["QA hand-over", (task) => (qaHandoverFailed(task) ? task.jiraHandover?.error || "failed" : null)],
];

/** What changed between two snapshots of a task, as the lines a watcher prints; the phase line comes first. */
export function taskEvents(before: DeliveryTaskResponse, after: DeliveryTaskResponse): string[] {
  const events: string[] = [];
  const phaseMoved = before.phase !== after.phase || before.phaseStatus !== after.phaseStatus;
  const repoMoved = after.phaseStatus === "RUNNING" && before.currentRepoIndex !== after.currentRepoIndex;
  // A start being prepared is RUNNING already: its session launching changes only preparingSince.
  const preparingMoved = preparing(before) !== preparing(after);
  if (phaseMoved || repoMoved || preparingMoved) events.push(phaseLine(after));
  const external = externalLine(after);
  if (external && external !== externalLine(before)) events.push(external);
  if (after.queued !== before.queued) events.push(after.queued ? "queued, waiting for a free session slot" : "left the queue");
  if (after.autopilot !== before.autopilot) events.push(`autopilot ${after.autopilot ? "on" : "off"}`);
  if (after.jiraStatus && after.jiraStatus !== before.jiraStatus) events.push(`Jira · ${after.jiraStatus}`);
  const previous = new Map(before.repoTargets.map((repo) => [repo.repo, repo]));
  for (const repo of after.repoTargets) events.push(...repoEvents(previous.get(repo.repo), repo));
  const remaining = new Set(after.repoTargets.map((repo) => repo.repo));
  for (const repo of before.repoTargets) {
    if (!remaining.has(repo.repo)) events.push(`${repo.repo} · removed from the task`);
  }
  for (const [label, text] of PROBLEMS) {
    const value = text(after);
    if (value && value !== text(before)) events.push(`problem · ${label}: ${value}`);
    else if (!value && text(before)) events.push(`${label} problem cleared`);
  }
  return events;
}
