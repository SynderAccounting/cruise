import type { DeliveryTaskResponse, QaStatusResponse, RepoTargetInfo } from "../api/types.js";
import { ago, formatUtc } from "./time.js";

/** Canonical pipeline order, as DeliveryPhase declares it. */
export const PHASE_ORDER = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT", "DONE"];

/** "kate@acme.example" -> "kate"; a display name without @ is returned as is. */
export function localPart(value: string | null | undefined): string {
  return value ? value.replace(/@.*$/, "") : "";
}

/** The person the task belongs to, in the portal's own precedence: operator, Jira assignee, whoever started it. */
export function ownerOf(task: Pick<DeliveryTaskResponse, "operatorEmail" | "assigneeEmail" | "assignee" | "startedBy">): string {
  return task.operatorEmail ?? task.assigneeEmail ?? task.assignee ?? task.startedBy ?? "";
}

const LABEL_WIDTH = 10;
const REPO_WIDTH = 12;

function label(text: string): string {
  return text.padEnd(LABEL_WIDTH);
}

/**
 * `●` the current phase, `–` disabled, `✓` completed, `·` not reached, in that precedence. DONE is always reachable and is
 * never shown as disabled. Where the project's own phases are known ([projectPhases]) only those are listed — a project
 * without QA shows no QA phase — together with any phase the task itself has, is in or went through.
 */
function pipeline(task: DeliveryTaskResponse, projectPhases?: string[]): string {
  const completed = new Set(task.phaseTimings.filter((timing) => timing.completedAt).map((timing) => timing.phase));
  const started = new Set(task.phaseTimings.filter((timing) => timing.startedAt).map((timing) => timing.phase));
  const shown = (phase: string) =>
    !projectPhases || phase === "DONE" || projectPhases.includes(phase) || task.phases.includes(phase) || phase === task.phase || started.has(phase);
  return PHASE_ORDER.filter(shown).map((phase) => {
    const disabled = phase !== "DONE" && !task.phases.includes(phase);
    const marker = phase === task.phase ? "●" : disabled ? "–" : completed.has(phase) ? "✓" : "·";
    return `${phase} ${marker}`;
  }).join("  ");
}

function unknownIfNull(value: string | number | null): string {
  return value === null ? "unknown" : String(value);
}

function repoLines(repo: RepoTargetInfo, width: number): string[] {
  const name = repo.repo.padEnd(width);
  if (!repo.prUrl) return [`${name}${repo.branchCreated ? "branch created, no PR yet" : "no branch yet"}`];
  const conflicts = repo.prConflicts === null ? "unknown" : repo.prConflicts ? "yes" : "no";
  const facts = [
    `PR ${unknownIfNull(repo.prState)}`,
    `CI ${unknownIfNull(repo.prCiState)}`,
    `approvals ${repo.approvalCount} (${repo.humanApprovalCount} human)`,
    `conflicts ${conflicts}`,
    `unresolved threads ${unknownIfNull(repo.prUnresolvedThreads)}`,
  ].join(" · ");
  return [`${name}${facts}`, `${"".padEnd(width)}${repo.prUrl}`];
}

/** What `cruise status` reads beside the task: the QA app's state in the QA phases, the place in the queue while queued. */
export interface CardExtras {
  /** The QA app's answer, or why it could not be read. */
  qa?: QaStatusResponse | { error: string };
  /** The task's place in the portal's queue, from 1; null when the portal did not say. */
  queuePosition?: number | null;
  /** The key of the task's project, its address on the portal; unknown, the card links the old address, which the portal redirects. */
  projectKey?: string;
  /** The slug of the project's organization, on a portal that addresses projects under it (`/o/{slug}/p/{key}`). */
  orgSlug?: string;
  /** The phases the task's project has, as the portal lists its stages; unknown (a failed read), every phase is shown. */
  phases?: string[];
}

function queuedLabel(queued: boolean, position: number | null | undefined): string {
  if (!queued) return "no";
  return position ? `yes, place ${position}` : "yes";
}

/** The card's QA environment panel: the test server the task is deployed on, or where it could go. Nothing when the QA app is not set up. */
function qaLines(qa: CardExtras["qa"]): string[] {
  if (!qa) return [];
  if ("error" in qa) return [`${label("QA env")}unavailable: ${qa.error}`];
  if (!qa.configured) return [];
  const card = qa.taskCard;
  if (!card) {
    const free = qa.availableNumbers ?? [];
    const where = free.length ? `free: ${free.map((number) => `#${number}`).join(", ")}` : `no server free, ${qa.queuedCount ?? 0} waiting in the queue`;
    return [`${label("QA env")}not deployed on a test server yet · ${where}`];
  }
  const head = [`test server #${card.number}`, card.status, card.infraStatus ? `infra ${card.infraStatus}` : null].filter(Boolean).join(" · ");
  return [
    `${label("QA env")}${head}`,
    ...Object.entries(card.deployedRepos).map(([repo, branch]) => `${label("")}${repo} → ${branch}`),
    ...(card.failedDeployments.length ? [`${label("")}failed deployments: ${card.failedDeployments.join(", ")}`] : []),
  ];
}

/** The task card: what the portal's card shows, in ten or so lines. */
export function renderTaskCard(task: DeliveryTaskResponse, server: string, now: number = Date.now(), extras: CardExtras = {}): string {
  const current = task.phaseTimings.find((timing) => timing.phase === task.phase);
  const since = current?.startedAt ? ` · since ${formatUtc(current.startedAt)} (${ago(current.startedAt, now)})` : "";
  const activity = task.lastActivityAt ? ` · last activity ${ago(task.lastActivityAt, now)}` : "";
  const labels = task.jiraLabels.length ? ` · labels ${task.jiraLabels.join(", ")}` : "";
  const repoWidth = Math.max(REPO_WIDTH, ...task.repoTargets.map((repo) => repo.repo.length + 2));
  const lines = [
    `${task.issueKey}  ${task.summary ?? ""}${task.issueType ? `  [${task.issueType}]` : ""}`,
    `${label("Phase")}${task.phase} · ${task.phaseStatus}${since}${activity}`,
    `${label("Jira")}${task.jiraStatus ?? "unknown"}${labels}`,
    `${label("Owner")}${ownerOf(task) || "nobody"} · started by ${task.startedBy ?? "nobody"} · autopilot ${task.autopilot ? "on" : "off"} · queued ${queuedLabel(task.queued, extras.queuePosition)}`,
    `${label("Pipeline")}${pipeline(task, extras.phases)}`,
    "Repos",
    ...(task.repoTargets.length ? task.repoTargets.flatMap((repo) => repoLines(repo, repoWidth).map((line) => `  ${line}`)) : ["  none"]),
    ...qaLines(extras.qa),
  ];
  const handover = task.jiraHandover;
  if (handover?.state === "RUNNING") {
    lines.push(
      `${label("Handover")}QA fields being worked out since ${formatUtc(handover.startedAt)} (${ago(handover.startedAt, now)}); the task moves to QA once they are on the Jira issue`,
    );
  }
  if (task.externalRun) {
    const run = task.externalRun;
    lines.push(`${label("External")}${run.kind} · ${run.state}${run.agent ? ` by ${run.agent}` : ""} · attempt ${run.attempt} · mode ${run.mode}`);
  }
  const problems = [
    task.githubTokenError ? `GitHub token: ${task.githubTokenError}` : null,
    task.jiraTransitionError ? `Jira transition: ${task.jiraTransitionError}` : null,
    task.reworkWarning ? `Rework: ${task.reworkWarning}` : null,
    handover?.state === "FAILED" ? `QA hand-over: ${handover.error ?? "failed"} — approve again to retry, or fill it in by hand on the card` : null,
  ].filter((problem): problem is string => problem !== null);
  problems.forEach((problem, index) => lines.push(`${label(index === 0 ? "Problems" : "")}${problem}`));
  lines.push(`${label("Open")}${cardUrl(server, task.issueKey, extras.projectKey, extras.orgSlug)}`);
  return lines.join("\n");
}

/** The task's card on the portal: under its project's address when the project is known. */
function cardUrl(server: string, issueKey: string, projectKey: string | undefined, orgSlug?: string): string {
  const org = projectKey && orgSlug ? `/o/${encodeURIComponent(orgSlug)}` : "";
  const project = projectKey ? `${org}/p/${encodeURIComponent(projectKey)}` : "";
  return `${server}${project}/delivery/${encodeURIComponent(issueKey)}`;
}
