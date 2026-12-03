import type { DeliveryTaskResponse } from "../api/types.js";
import { qaHandoverFailed, qaHandoverFailure } from "../delivery/qaHandover.js";
import { betweenRepos, externalPhase, handingOver, isQaPhase, qaStanding, runNextAllowed } from "../delivery/rules.js";

/**
 * How long a phase may stay PENDING after a start or an approval, before the start is taken as never having happened.
 */
export const START_GRACE_MS = 120_000;
/**
 * How long WAITING_APPROVAL must hold between repositories, or under autopilot, before it counts as a stop. Between
 * repositories a hand-over with a known last activity keeps the watch going until it is stale (`handingOver`); this
 * covers one whose last activity is unknown.
 */
export const SETTLE_MS = 60_000;
/**
 * How long a WAITING_APPROVAL or FAILED reached while watching, or seen right after the command started the phase,
 * must hold before it counts as a stop. The portal shows WAITING_APPROVAL before a repository's completion work (docs
 * push, PR detection, Jira comment, a GitHub token check that may still set FAILED), and a watchdog restart or a
 * Retry & continue shows FAILED for a moment: the killed session writes it after the new one has started.
 */
export const HOLD_MS = 30_000;

export interface VerdictContext {
  /** How long the task has shown its current phase, status and repository, in or out of the queue. */
  heldMs: number;
  /** The command just started a phase, so a short PENDING is expected. */
  expectStart: boolean;
  /** The phase or status changed since watching began, or the task entered or left the queue. */
  moved: boolean;
  /** The time now by the portal's clock, to tell a hand-over to the next repository from one the portal never finished. */
  now: number;
}

export interface Verdict {
  exitCode: number;
  message: string;
}

/** Whether watching stops now because the task finished, failed or waits for a person. Null keeps watching. */
export function verdict(task: DeliveryTaskResponse, ctx: VerdictContext): Verdict | null {
  const { issueKey: key, phase, phaseStatus: status } = task;
  if (phase === "DONE") return { exitCode: 0, message: `${key} is done.` };
  if (status === "RUNNING") return null;
  if (status === "PENDING") return pending(task, ctx);
  // WAITING_APPROVAL or FAILED; COMPLETED only ever comes with DONE. The portal starts the next repository itself.
  if (handingOver(task, ctx.now)) return null;
  if (ctx.heldMs < requiredHold(task, ctx)) return null;
  if (status === "FAILED") return failed(task);
  // The approval did not go through: its QA hand-over could not finish, and the phase waits for approval again.
  if (qaHandoverFailed(task)) return { exitCode: 1, message: qaHandoverFailure(task) };
  return waiting(task);
}

function pending(task: DeliveryTaskResponse, ctx: VerdictContext): Verdict | null {
  const { issueKey: key, phase } = task;
  if (task.queued) return null;
  // People move the QA phases on and `cruise run` refuses them: nothing starts there by itself, so no start is waited for.
  // A QA rework or a merge borrows the status for its session and gives the PENDING back.
  if (isQaPhase(phase)) return { exitCode: 0, message: `${phase} of ${key} is with QA.` };
  const startExpected = ctx.expectStart || ctx.moved;
  if (startExpected && ctx.heldMs < START_GRACE_MS) return null;
  if (phase === "REVIEW" && task.reviewByAgent) return { exitCode: 0, message: `REVIEW of ${key} waits for the agent that implemented it.` };
  return { exitCode: startExpected ? 1 : 0, message: `${phase} of ${key} has not started. Start it with \`cruise run ${key}\`.` };
}

/**
 * How long a WAITING_APPROVAL or FAILED must hold before watching stops on it: a local phase settles between
 * repositories and while autopilot moves on, and a status reached while watching, or seen right after the command
 * started or continued the phase, may still change back.
 */
function requiredHold(task: DeliveryTaskResponse, ctx: VerdictContext): number {
  const autopilotMovesOn = task.phaseStatus === "WAITING_APPROVAL" && task.autopilot && runNextAllowed(task.phase) && !externalPhase(task);
  const settle = betweenRepos(task) || autopilotMovesOn ? SETTLE_MS : 0;
  return Math.max(settle, ctx.moved || ctx.expectStart ? HOLD_MS : 0);
}

function failed(task: DeliveryTaskResponse): Verdict {
  const { issueKey: key, phase } = task;
  if (isQaPhase(phase)) return { exitCode: 1, message: `${phase} of ${key} failed. Run the QA rework again with \`cruise changes ${key}\`.` };
  if (phase === "REVIEW" && task.reviewByAgent) {
    return { exitCode: 1, message: `REVIEW of ${key} failed. Continue it with \`cruise run ${key} --retry\`.` };
  }
  if (task.approvableDespiteFailure) {
    return {
      exitCode: 1,
      message: `${phase} of ${key} failed, but every repository has a PR or its implement.md. Approve it anyway with \`cruise approve ${key} --anyway\`, or retry with \`cruise run ${key} --retry\`.`,
    };
  }
  return {
    exitCode: 1,
    message: `${phase} of ${key} failed. Continue the failed run with \`cruise run ${key} --retry\`, or start it over with \`cruise run ${key}\`.`,
  };
}

function waiting(task: DeliveryTaskResponse): Verdict {
  const { issueKey: key, phase } = task;
  if (isQaPhase(phase)) return { exitCode: 0, message: qaStanding(task) };
  if (phase === "REVIEW") {
    const autopilot = task.autopilot && task.phases.some(isQaPhase) ? " Autopilot moves it on once every PR is approved." : "";
    return { exitCode: 0, message: `REVIEW of ${key} is waiting for approval. Approve it with \`cruise approve ${key}\`.${autopilot}` };
  }
  return {
    exitCode: 0,
    message: `${phase} of ${key} is waiting for your approval: \`cruise approve ${key} --run-next\` starts the next phase, \`cruise approve ${key}\` only approves.`,
  };
}
