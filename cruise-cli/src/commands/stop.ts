import type { Command } from "commander";
import { getTask, normalizeKey, requireTask, stopPhase } from "../api/delivery.js";
import type { DeliveryTaskResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { stopPlan, stoppedHint } from "../delivery/rules.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";

export function registerStop(program: Command): void {
  program
    .command("stop")
    .description("Stop the session running on a task, like the Stop button on the task card")
    .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
    .action(async (rawKey: string, _flags: unknown, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const key = normalizeKey(rawKey);
      const task = await requireTask(ctx.client, key);
      const plan = stopPlan(task, { now: ctx.client.portalNow() });
      if (plan.kind === "refuse") {
        if (plan.exitCode !== 0) throw new CliError(plan.message, plan.exitCode);
        if (ctx.json) printJson(ctx, task);
        else ctx.out(plan.message);
        return;
      }
      const { stopped, late } = await stop(ctx, task);
      if (ctx.json) {
        printJson(ctx, stopped);
        return;
      }
      ctx.out(late ? `The portal did not confirm the stop, but ${stopped.phase} of ${key} is FAILED now.` : `Stopped ${stopped.phase} of ${key}.`);
      ctx.out(stoppedHint(stopped));
    });
}

/**
 * `stopPhase`, and when it fails without a verdict (no answer in time, a lost answer, the proxy's own 502/504) a
 * re-read: a task that is FAILED now has stopped, whoever stopped it. One that still runs, or cannot be read, is said
 * as such rather than stopped again.
 */
async function stop(ctx: Context, task: DeliveryTaskResponse): Promise<{ stopped: DeliveryTaskResponse; late: boolean }> {
  const key = task.issueKey;
  const check = `Check with \`cruise status ${key}\` and stop it again if it still runs.`;
  try {
    return { stopped: await stopPhase(ctx.client, task.id), late: false };
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const now = await recheck(() => getTask(ctx.client, task.id), `The portal did not confirm the stop of ${task.phase} of ${key}. ${check}`);
    if (now.phaseStatus === "FAILED") return { stopped: now, late: true };
    throw new CliError(`The portal did not confirm the stop; ${now.phase} of ${key} is still ${now.phaseStatus}. ${check}`);
  }
}
