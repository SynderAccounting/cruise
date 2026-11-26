import type { Command } from "commander";
import { getTask, normalizeKey, qaStatus, requireTask, startQa } from "../api/delivery.js";
import type { DeliveryTaskResponse, StartQaResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { qaStarted, startQaPlan } from "../delivery/rules.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";

export type StartQaFlags = { auto?: boolean; server?: string };

export function registerStartQa(program: Command): void {
  program
    .command("start-qa")
    .description("Start QA on a task in PREPARATION, like Start QA on the task card")
    .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
    .option("--auto", "have the QA app deploy the task on a free test server (default: you deploy it by hand)")
    .option("--server <n>", "deploy it on this test server; implies --auto")
    .action(async (rawKey: string, flags: StartQaFlags, command: Command) => {
      const testServer = flags.server === undefined ? undefined : testServerNumber(flags.server);
      const auto = Boolean(flags.auto) || testServer !== undefined;
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const key = normalizeKey(rawKey);
      const task = await requireTask(ctx.client, key);
      const plan = startQaPlan(task);
      if (plan.kind === "refuse") {
        if (plan.exitCode !== 0) throw new CliError(plan.message, plan.exitCode);
        if (ctx.json) printJson(ctx, task);
        else ctx.out(plan.message);
        return;
      }
      if (auto) await checkDeploy(ctx, task, testServer);
      const response = await start(ctx, task, auto ? "AUTO" : "MANUAL", testServer);
      for (const warning of response?.warnings ?? []) ctx.err(`Warning: ${warning}`);
      if (ctx.json) {
        printJson(ctx, await getTask(ctx.client, task.id));
        return;
      }
      ctx.out(response ? response.message : `The portal did not confirm Start QA, but QA has started on ${key}.`);
      ctx.out(`When QA is done: \`cruise approve ${key}\`.`);
    });
}

function testServerNumber(value: string): number {
  const number = Number(value);
  if (!Number.isInteger(number) || number < 1) throw new CliError("--server takes a test server's number, e.g. --server 3.");
  return number;
}

/**
 * The card's checks before a deploy: the QA app must be set up, and a server chosen by number must be free. With none
 * free and none chosen, the QA app queues the deploy, which the card says too.
 */
async function checkDeploy(ctx: Context, task: DeliveryTaskResponse, testServer: number | undefined): Promise<void> {
  const qa = await qaStatus(ctx.client, task.id);
  if (!qa.configured) {
    throw new CliError(`The Test Server connection is not set up on ${ctx.server} (Organization settings → Test Server); start QA without --auto and deploy by hand.`);
  }
  const free = qa.availableNumbers ?? [];
  if (testServer !== undefined && !free.includes(testServer)) {
    throw new CliError(
      free.length
        ? `Test server #${testServer} is not free. Free: ${free.map((number) => `#${number}`).join(", ")}.`
        : `Test server #${testServer} is not free, and neither is any other; leave out --server to have the QA app queue the deploy.`,
    );
  }
  if (testServer === undefined && free.length === 0) {
    const waiting = qa.queuedCount ? ` behind ${qa.queuedCount} waiting` : "";
    ctx.err(`No test server is free; the QA app queues the deploy${waiting}.`);
  }
}

/**
 * `startQa`, and when it fails without a verdict (no answer in time, a lost answer, the proxy's own 502/504) a re-read:
 * Start QA stamps PREPARATION's start, in both modes, so a stamp that is there now means it went through; what it
 * answered is lost (undefined). Anything else may still be on its way, and is said as such rather than sent again.
 */
async function start(ctx: Context, task: DeliveryTaskResponse, mode: "MANUAL" | "AUTO", testServer: number | undefined): Promise<StartQaResponse | undefined> {
  const key = task.issueKey;
  try {
    return await startQa(ctx.client, task.id, mode, testServer);
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm Start QA on ${key}; nothing shows it started. Check with \`cruise status ${key}\` before starting it again.`;
    const now = await recheck(() => getTask(ctx.client, task.id), uncertain);
    if (!qaStarted(now)) throw new CliError(uncertain);
    return undefined;
  }
}
