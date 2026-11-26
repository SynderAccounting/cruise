import type { DeliveryTaskResponse, RepoTargetInfo } from "../api/types.js";
import { PHASE_ORDER } from "../render/task.js";
import { formatUtc } from "../render/time.js";

/** The phases people drive: Start QA, testing and the QA verdict. */
export const QA_PHASES = ["PREPARATION", "TESTING", "TEST_RESULT"];

/** The agent phases before REVIEW, the only ones where the card offers "Approve & Run Next". */
const RUN_NEXT_PHASES = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT"];

/** The phases a full rework can start a task over from, in pipeline order. */
const RESTARTABLE_PHASES = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT"];

export function isQaPhase(phase: string): boolean {
  return QA_PHASES.includes(phase);
}

export function runNextAllowed(phase: string): boolean {
  return RUN_NEXT_PHASES.includes(phase);
}

/** Start QA (or an autopilot deploy, or a QA agent) stamps PREPARATION's start; only then does the card offer Approve. */
export function qaStarted(task: DeliveryTaskResponse): boolean {
  return qaStartedAt(task) !== null;
}

function qaStartedAt(task: DeliveryTaskResponse): string | null {
  return task.phaseTimings.find((timing) => timing.phase === "PREPARATION" && timing.startedAt !== null)?.startedAt ?? null;
}

/** Where a QA phase waiting for people stands, and who moves it on: what `run` refuses with and a watch stops on. */
export function qaStanding(task: DeliveryTaskResponse): string {
  const { issueKey: key, phase } = task;
  if (phase === "PREPARATION" && !qaStarted(task)) {
    return task.canActOnQa ? `${key} is ready for QA. Start it with \`cruise start-qa ${key}\`.` : `${key} is ready for QA. QA starts it.`;
  }
  const next = task.canActOnQa ? ` When QA is done: \`cruise approve ${key}\`.` : " QA approves it in the portal.";
  return `${phase} of ${key} is with QA.${next}`;
}

/**
 * The portal accepted a start of the phase and is preparing it on a worker (Jira, the workspaces, the documents): the
 * task is RUNNING with `preparingSince` set until the session launches.
 */
export function preparing(task: DeliveryTaskResponse): boolean {
  return task.phaseStatus === "RUNNING" && Boolean(task.preparingSince);
}

/**
 * The review was approved and the portal is working out the QA hand-over fields before it moves the task to QA: RUNNING,
 * but no phase of the task runs. Not [handingOver], which is a phase between two repositories.
 */
export function qaHandoverRunning(task: DeliveryTaskResponse): boolean {
  return task.phaseStatus === "RUNNING" && task.jiraHandover?.state === "RUNNING";
}

/** Repositories the current run covers: the rework scope when there is one, else all of the task's. */
export function scopeSize(task: DeliveryTaskResponse): number {
  return task.reworkRepos?.length || task.repoTargets.length;
}

/**
 * An external agent runs the current phase: its run's kind matches the phase, or the phase is a REVIEW the
 * implementing agent runs (an agent's REVIEW rounds are kind `REVIEW_REWORK`, not `REVIEW`). Its runs never move
 * `currentRepoIndex`.
 */
export function externalPhase(task: DeliveryTaskResponse): boolean {
  if (!task.externalRun) return false;
  return task.externalRun.kind === task.phase || (task.phase === "REVIEW" && task.reviewByAgent);
}

/**
 * The phase waits between two repositories: a local phase runs one session per repository and shows
 * WAITING_APPROVAL for a while after each one (docs pushed, PR detected) before the next one starts. The QA phases,
 * a REVIEW the implementing agent runs and an external agent's run have no sessions per repository.
 */
export function betweenRepos(task: DeliveryTaskResponse): boolean {
  const sessionPerRepo = !isQaPhase(task.phase) && !(task.phase === "REVIEW" && task.reviewByAgent);
  return task.phaseStatus === "WAITING_APPROVAL" && sessionPerRepo && !externalPhase(task) && task.currentRepoIndex < scopeSize(task) - 1;
}

/** How long after a repository's session ended a phase between two repositories still counts as moving on. */
export const HANDOVER_STALE_MS = 300_000;

/**
 * The portal is moving a phase between two repositories on to the next one. A repository's session ends by appending
 * its end marker to the log, which stamps `lastActivityAt`, and the task shows WAITING_APPROVAL; the portal's
 * end-of-session handler then pushes the docs, reads the PR URL and comments in Jira (seconds, a minute or two at
 * worst), moves `currentRepoIndex` on, sets RUNNING and starts the next session. An approval meanwhile would be undone
 * when the handler saves its own copy of the task. A handler that dies (a portal restart, an exception) leaves the task
 * like this for good, and the card offers Approve there, so a hand-over counts as live only for HANDOVER_STALE_MS
 * after the session ended; with no readable `lastActivityAt` it does not. A GitHub token problem found at the end of a
 * session sets FAILED instead, so it never looks like a hand-over. `now` is the portal's clock (`ApiClient.portalNow`), the
 * one `lastActivityAt` was stamped by.
 */
export function handingOver(task: DeliveryTaskResponse, now: number): boolean {
  if (!betweenRepos(task) || !task.lastActivityAt) return false;
  const endedAt = Date.parse(task.lastActivityAt);
  return !Number.isNaN(endedAt) && now - endedAt < HANDOVER_STALE_MS;
}

/** Why a command does not call the portal. Exit code 0 means there was nothing to do, not that something failed. */
export interface Refusal {
  kind: "refuse";
  message: string;
  exitCode: number;
}

export type StartPlan = { kind: "start" } | { kind: "continue" } | { kind: "attach" } | Refusal;
export type ApprovePlan = { kind: "advance"; autoStart: boolean } | Refusal;
export type StopPlan = { kind: "stop" } | Refusal;
export type StartQaPlan = { kind: "start" } | Refusal;
export type MergePlan = { kind: "merge"; target: RepoTargetInfo } | Refusal;
export type ChangesPlan = { kind: "changes" } | { kind: "qa" } | Refusal;
export type ReworkPlan = { kind: "rework"; from: string } | Refusal;
/** The repositories a rework covers: undefined for all of them, which is also what naming all of them means. */
export type ScopeChoice = { kind: "scope"; repos: string[] | undefined } | Refusal;

export function refuse(message: string, exitCode = 1): Refusal {
  return { kind: "refuse", message, exitCode };
}

/**
 * What `cruise run` does, mirroring the task card: Start for PENDING and FAILED outside the QA phases (and not for a
 * REVIEW the implementing agent runs), Retry & continue for RUNNING and FAILED, nothing on a done task. A phase the
 * portal is moving on to its next repository is watched like a running one: `cruise approve` refuses it meanwhile.
 */
export function startPlan(task: DeliveryTaskResponse, { retry, now }: { retry: boolean; now: number }): StartPlan {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (phase === "DONE") return refuse(`${key} is done; there is nothing to run.`, 0);
  if (isQaPhase(phase)) return qaRefusal(task);
  if (retry) {
    if (status === "RUNNING" || status === "FAILED") return { kind: "continue" };
    return refuse(`Nothing to retry: ${phase} of ${key} is ${status}.`);
  }
  if (status === "RUNNING" || handingOver(task, now)) return { kind: "attach" };
  if (phase === "REVIEW" && task.reviewByAgent && (status === "PENDING" || status === "FAILED")) {
    return refuse(`REVIEW of ${key} is run by the agent that implemented it; there is nothing to start.`);
  }
  if (status === "PENDING" || status === "FAILED") return { kind: "start" };
  const runNext = runNextAllowed(phase) ? " --run-next" : "";
  return refuse(`${phase} of ${key} is waiting for approval. Approve it with \`cruise approve ${key}${runNext}\`.`);
}

/**
 * What `cruise approve` does, mirroring the card's Approve buttons. The portal checks less than the card (it would
 * close a done task again and approve PREPARATION before QA starts), so these rules run before the call.
 */
export function approvePlan(task: DeliveryTaskResponse, { runNext, anyway }: { runNext: boolean; anyway: boolean }): ApprovePlan {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (phase === "DONE") return refuse(`${key} is done; there is nothing to approve.`);
  if (runNext && !runNextAllowed(phase)) return refuse("--run-next is only available in RESEARCH, DESIGN, PLAN and IMPLEMENT.");
  if (status === "FAILED") {
    if (!task.approvableDespiteFailure) {
      const retry = isQaPhase(phase) ? `Run the QA rework again with \`cruise changes ${key}\`.` : `Retry it with \`cruise run ${key} --retry\`.`;
      return refuse(`${phase} of ${key} failed; there is nothing to approve. ${retry}`);
    }
    if (!anyway) {
      const flags = runNext ? "--anyway --run-next" : "--anyway";
      return refuse(
        `${phase} of ${key} failed, but every repository has a PR or its implement.md. Approve it anyway with \`cruise approve ${key} ${flags}\`.`,
      );
    }
    return { kind: "advance", autoStart: runNext };
  }
  if (status !== "WAITING_APPROVAL" && status !== "COMPLETED") return refuse(`Nothing to approve: ${phase} of ${key} is ${status}.${notReadyHint(task)}`);
  if (isQaPhase(phase)) {
    if (phase === "PREPARATION" && !qaStarted(task)) {
      return refuse(task.canActOnQa ? `QA has not started on ${key}. Start it with \`cruise start-qa ${key}\` first.` : `QA has not started on ${key}; QA starts it.`);
    }
    if (!task.canActOnQa) {
      return refuse(`Approving the QA phase is for the QA role. Ask QA, or add the dev-testing label to the Jira issue of ${key}.`);
    }
  }
  return { kind: "advance", autoStart: runNext };
}

/**
 * What `cruise start-qa` does, mirroring the card's Start QA: offered in PREPARATION until QA has started, not while a
 * session runs there, on a task with repositories, to those who may act on the QA phases. The portal itself would start
 * QA again (a redeploy) and checks less; the card offers it once. QA that is under way, or a done task, leaves nothing
 * to do, which is not an error.
 */
export function startQaPlan(task: DeliveryTaskResponse): StartQaPlan {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (phase === "DONE") return refuse(`${key} is done; there is no QA to start.`, 0);
  if (!task.phases.includes("PREPARATION")) return refuse(`${key} has no QA phases.`);
  const startedAt = qaStartedAt(task);
  if (phase === "PREPARATION" && startedAt) return refuse(`QA started on ${key} at ${formatUtc(startedAt)}; there is nothing to start.`, 0);
  if (phase === "TESTING" || phase === "TEST_RESULT") return refuse(`${key} is in ${phase}; QA is under way.`, 0);
  if (phase !== "PREPARATION") return refuse(`${key} is in ${phase}; Start QA comes with PREPARATION.`);
  if (status === "RUNNING") return refuse(`A session is running on PREPARATION of ${key}; start QA once it has finished (\`cruise watch ${key}\`).`);
  if (task.repoTargets.length === 0) return refuse(`${key} has no repositories; there is nothing to test.`);
  if (!task.canActOnQa) return refuse(`Starting QA is for the QA role. Ask QA, or add the dev-testing label to the Jira issue of ${key}.`);
  return { kind: "start" };
}

/** "PR #8841" from a pull request's URL; "its PR" when the URL has no number. */
export function prName(target: RepoTargetInfo): string {
  const number = target.prUrl?.match(/\/pull\/(\d+)/)?.[1];
  return number ? `PR #${number}` : "its PR";
}

/** "a", "a and b", "a, b and c". */
function andList(items: string[]): string {
  return items.length < 2 ? items.join("") : `${items.slice(0, -1).join(", ")} and ${items.at(-1)}`;
}

function openPr(target: RepoTargetInfo): boolean {
  return Boolean(target.prUrl) && target.prState !== "MERGED" && target.prState !== "CLOSED";
}

/**
 * What `cruise merge` does, mirroring Merge conflicts on the card's repository rows: offered on an open pull request whose
 * PR Info shows conflicts, refused on a done task and while anything runs on it. Without a repository named, the one with
 * conflicts is taken. A task with nothing to merge, done or without conflicts, is no error. The portal asks GitHub again
 * before it starts, and answers that the conflicts are gone when they are.
 */
export function mergePlan(task: DeliveryTaskResponse, { repo }: { repo?: string }): MergePlan {
  const key = task.issueKey;
  if (task.phase === "DONE") return refuse(`${key} is done; there is nothing to merge any more.`, 0);
  let target: RepoTargetInfo | undefined;
  if (repo === undefined) {
    const conflicting = task.repoTargets.filter((candidate) => openPr(candidate) && candidate.prConflicts === true);
    if (conflicting.length === 0) return refuse(`PR Info shows no merge conflicts on ${key}.`, 0);
    if (conflicting.length > 1) return refuse(`${andList(conflicting.map((candidate) => candidate.repo))} have merge conflicts; choose one with --repo.`);
    target = conflicting[0];
  } else {
    target = task.repoTargets.find((candidate) => candidate.repo === repo);
    if (!target) return refuse(`${key} has no repository ${repo}. Its repositories: ${task.repoTargets.map((candidate) => candidate.repo).join(", ")}.`);
    if (!target.prUrl) return refuse(`${repo} has no pull request to merge into.`);
    if (!openPr(target)) return refuse(`${repo} ${prName(target)} is ${target.prState}; there is nothing to merge into.`);
    if (target.prConflicts === null) return refuse(`PR Info does not know yet whether ${repo} ${prName(target)} has merge conflicts.`, 0);
    if (!target.prConflicts) return refuse(`PR Info shows no merge conflicts in ${repo} ${prName(target)}.`, 0);
  }
  if (task.phaseStatus === "RUNNING") return refuse(`Something is running on ${key}; merge once it has finished (\`cruise watch ${key}\`).`);
  return { kind: "merge", target };
}

/** `cruise run` never runs a QA phase: say where it stands and who moves it on. */
function qaRefusal(task: DeliveryTaskResponse): Refusal {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (status === "FAILED") return refuse(`${phase} of ${key} failed. Run the QA rework again with \`cruise changes ${key}\`.`);
  // A QA rework, or a merge of the base branch, runs a session in a QA phase.
  if (status === "RUNNING") return refuse(`A session is running on ${phase} of ${key}; watch it with \`cruise watch ${key}\`.`);
  if (status === "PENDING") return refuse(`${phase} of ${key} is with QA.`);
  return refuse(qaStanding(task));
}

/** Where a phase that is not ready for approval goes next, never pointing at a command that would refuse it. */
function notReadyHint(task: DeliveryTaskResponse): string {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (status === "RUNNING") return ` Watch it with \`cruise watch ${key}\`.`;
  if (status !== "PENDING" || isQaPhase(phase)) return "";
  if (phase === "REVIEW" && task.reviewByAgent) return " It waits for the agent that implemented it.";
  return ` Start it with \`cruise run ${key}\`.`;
}

/** What `cruise stop` does: the card shows Stop only while the phase runs, though the portal would mark anything FAILED. */
export function stopPlan(task: DeliveryTaskResponse, { now }: { now: number }): StopPlan {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (phase === "DONE") return refuse(`${key} is done; there is nothing to stop.`, 0);
  if (status === "RUNNING") return { kind: "stop" };
  if (handingOver(task, now)) {
    return refuse(`${phase} of ${key} is moving on to its next repository; stop it once the next session has started (\`cruise watch ${key}\`).`);
  }
  return refuse(`Nothing to stop: ${phase} of ${key} is ${status}.`, 0);
}

/** What comes after a stop, which leaves the phase FAILED. */
export function stoppedHint(task: DeliveryTaskResponse): string {
  const { issueKey: key, phase } = task;
  if (isQaPhase(phase)) return `Run the QA rework again with \`cruise changes ${key}\`.`;
  if (phase === "REVIEW" && task.reviewByAgent) return `Continue it with \`cruise run ${key} --retry\`.`;
  return `Continue it with \`cruise run ${key} --retry\`, or start it over with \`cruise run ${key}\`.`;
}

/**
 * What `cruise changes` does, mirroring the card's Changes by review: on the QA phases "Apply to PR" in any status,
 * elsewhere a run of the phase again with the feedback once it has finished or failed. A phase being handed over to its
 * next repository is refused as `approve` refuses it: the portal's own wrap-up would walk over the run.
 */
export function changesPlan(task: DeliveryTaskResponse, { now, feedback }: { now: number; feedback: string | undefined }): ChangesPlan {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (phase === "DONE") return refuse(`${key} is done; there is nothing to change. Start it over with \`cruise rework ${key}\`.`);
  if (task.repoTargets.length === 0) return refuse(`${key} has no repositories; there is nothing to change.`);
  if (isQaPhase(phase)) return { kind: "qa" };
  if (status === "RUNNING") {
    return refuse(
      `A session is running on ${phase} of ${key}; request changes once it has finished (\`cruise watch ${key}\`), or stop it first (\`cruise stop ${key}\`).`,
    );
  }
  if (status === "PENDING") {
    if (phase === "REVIEW" && task.reviewByAgent) return refuse(`REVIEW of ${key} waits for the agent that implemented it; there is nothing to change yet.`);
    return refuse(`${phase} of ${key} has not run yet; there is nothing to change. Start it with \`cruise run ${key}\`.`);
  }
  if (handingOver(task, now)) {
    return refuse(`${phase} of ${key} is between repositories; request changes once the whole phase has finished (\`cruise watch ${key}\`).`);
  }
  if (status !== "WAITING_APPROVAL" && status !== "FAILED") return refuse(`Nothing to change: ${phase} of ${key} is ${status}.`);
  if (!feedback || feedback.length < 5) return refuse('Say what must change: -m "<text>" or -F <file>, at least 5 characters.');
  return { kind: "changes" };
}

/**
 * The phases a full rework can start `task` over from: its own among RESEARCH, DESIGN, PLAN and IMPLEMENT, up to the one
 * it is in — starting over from a phase it has not reached would skip the current one and its approval.
 */
export function restartablePhases(task: DeliveryTaskResponse): string[] {
  const current = PHASE_ORDER.indexOf(task.phase);
  return RESTARTABLE_PHASES.filter((phase) => task.phases.includes(phase) && PHASE_ORDER.indexOf(phase) <= current);
}

/** The card's preselection: IMPLEMENT when the task has it, else the last phase it can start over from. */
export function defaultReworkFrom(task: DeliveryTaskResponse): string | undefined {
  const phases = restartablePhases(task);
  return phases.includes("IMPLEMENT") ? "IMPLEMENT" : phases.at(-1);
}

/** What `cruise rework` does, mirroring the card's Full rework: offered in any phase and status, DONE included. */
export function reworkPlan(task: DeliveryTaskResponse, { from }: { from?: string }): ReworkPlan {
  const key = task.issueKey;
  if (task.repoTargets.length === 0) return refuse(`${key} has no repositories; there is nothing to rework.`);
  const phases = restartablePhases(task);
  const wanted = from === undefined ? defaultReworkFrom(task) : from.trim().toUpperCase();
  if (phases.length === 0 || wanted === undefined) return refuse(`${key} has no phase to start over from.`);
  if (!phases.includes(wanted)) return refuse(`${key} can be started over from: ${phases.join(", ")}.`);
  return { kind: "rework", from: wanted };
}

/**
 * The repositories `--repo` names, checked against the task's. Like the card, a scope is sent only for a part of two or
 * more repositories: none named, or all of them, is every repository.
 */
export function reworkScope(task: DeliveryTaskResponse, wanted: string[]): ScopeChoice {
  const all = task.repoTargets.map((target) => target.repo);
  const unknown = wanted.filter((repo) => !all.includes(repo));
  if (unknown.length) return refuse(`${task.issueKey} has no repository ${unknown.join(", ")}. Its repositories: ${all.join(", ")}.`);
  const named = all.filter((repo) => wanted.includes(repo));
  return { kind: "scope", repos: named.length === 0 || named.length === all.length ? undefined : named };
}
