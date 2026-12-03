import type { Command } from "commander";
import { advance, getTask, normalizeKey, requireTask } from "../api/delivery.js";
import type { DeliveryTaskResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { qaHandoverFailed, qaHandoverFailure, qaHandoverRunning } from "../delivery/qaHandover.js";
import { approvePlan, handingOver, preparing, runNextAllowed } from "../delivery/rules.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";
import { follow } from "../watch/follow.js";
import { addWatchFlags, parseLines, type WatchFlags } from "./watch.js";

export type ApproveFlags = WatchFlags & { runNext?: boolean; anyway?: boolean; watch?: boolean };

export function registerApprove(program: Command): void {
  addWatchFlags(
    program
      .command("approve")
      .description("Approve the current phase, like the Approve buttons on the task card")
      .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
      .option("--run-next", "start the next phase right away (RESEARCH, DESIGN, PLAN and IMPLEMENT only)")
      .option("--anyway", "approve an IMPLEMENT that failed but has a PR or implement.md in every repository")
      .option("--watch", "watch what comes next after approving; starts the next phase where --run-next is allowed"),
  ).action(async (rawKey: string, flags: ApproveFlags, command: Command) => {
    const lines = parseLines(flags.lines);
    const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
    const key = normalizeKey(rawKey);
    const task = await requireTask(ctx.client, key);
    const runNext = Boolean(flags.runNext || (flags.watch && runNextAllowed(task.phase)));
    const plan = approvePlan(task, { runNext, anyway: Boolean(flags.anyway) });
    if (plan.kind === "refuse") throw new CliError(plan.message, plan.exitCode);
    // The portal's end-of-session handler is still working on its own copy of the task here; saving it would undo the
    // approval. A hand-over it never finished is approved, as on the card.
    if (handingOver(task, ctx.client.portalNow())) {
      throw new CliError(`${task.phase} of ${key} is between repositories; approve once the whole phase has finished (\`cruise watch ${key}\`).`);
    }
    const next = await approve(ctx, task, plan.autoStart);
    // The QA hand-over the approval started ended at once, unfinished: nothing moved, and there is nothing to watch.
    if (qaHandoverFailed(next)) {
      if (ctx.json) printJson(ctx, next);
      throw new CliError(qaHandoverFailure(next));
    }
    if (!ctx.json) {
      ctx.out(
        qaHandoverRunning(next)
          ? `Approved ${task.phase} of ${key} — handing over to QA: the hand-over fields are being worked out; the task moves on once they are on the Jira issue.`
          : `Approved ${task.phase} of ${key}. Now ${next.phase} · ${next.phaseStatus}${preparing(next) ? " · preparing" : ""}.`,
      );
    }
    if (plan.autoStart && didNotStart(next)) {
      if (ctx.json) printJson(ctx, next);
      throw new CliError(`${next.phase} of ${key} did not start; see \`cruise status ${key}\`.`);
    }
    if (flags.watch) await follow(ctx, next, { log: flags.log, lines, expectStart: plan.autoStart });
    else if (ctx.json) printJson(ctx, next);
  });
}

/**
 * `advance`, and when it fails without a verdict (no answer in time, a lost answer, or the proxy's own 502/504 page)
 * a re-read: the portal approves and starts the next phase in one transaction (the start is only accepted there and
 * prepared after it), so a phase that moved on means the approval went through, with any start already
 * tried. A phase that has not moved, or a task that cannot be read again, may still be on its way: say so rather than
 * approve again.
 */
async function approve(ctx: Context, task: DeliveryTaskResponse, autoStart: boolean): Promise<DeliveryTaskResponse> {
  try {
    return await advance(ctx.client, task.id, autoStart);
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm the approval of ${task.phase} of ${task.issueKey}; it may still be in progress. Check with \`cruise status ${task.issueKey}\` before approving again.`;
    const now = await recheck(() => getTask(ctx.client, task.id), uncertain);
    // Leaving REVIEW the phase stays while the QA hand-over runs: a hand-over under way is the approval gone through.
    if (now.phase !== task.phase || qaHandoverRunning(now)) return now;
    throw new CliError(uncertain);
  }
}

/**
 * The next phase was asked to start and is not running. A start that failed leaves it PENDING (a queued one starts
 * later, which is not a failure): one the portal refused (a start already being
 * prepared, no free session slot), with the reason in the log. A hand-off to an external agent that failed leaves it
 * FAILED. An accepted start is RUNNING while it is prepared; a preparation that fails
 * afterwards is for the watch to report.
 */
function didNotStart(next: DeliveryTaskResponse): boolean {
  if (next.phase === "DONE") return false;
  return (next.phaseStatus === "PENDING" && !next.queued) || next.phaseStatus === "FAILED";
}
