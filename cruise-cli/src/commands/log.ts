import type { Command } from "commander";
import { archivedLog, archivedLogs, bugFixes, getLogSince, normalizeKey, requireTask } from "../api/delivery.js";
import type { ArchivedLogSummary, DeliveryTaskResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { latestOfPhase, numberArchive, pickArchived, type NumberedLog } from "../delivery/logs.js";
import { CliError } from "../errors.js";
import { describeArchived, renderArchive } from "../render/logs.js";
import { PHASE_ORDER } from "../render/task.js";
import { sanitize } from "../watch/sanitize.js";

export type LogFlags = { list?: boolean; archived?: string; phase?: string; bug?: string };

/** The phases that have a session log: every one but DONE. */
const LOGGED_PHASES = PHASE_ORDER.filter((phase) => phase !== "DONE");

export function registerLog(program: Command): void {
  program
    .command("log")
    .description("Print a task's session log: the current one, one the portal archived when the log was replaced, or a bug fix's")
    .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
    .option("--list", "list the archived logs, numbered from the oldest, and the current one")
    .option("--archived <n>", "print archived log n of --list, or the archived log with this id")
    .option("--phase <phase>", "print the phase's latest log: the current one while the task is in it, else its newest archived one")
    .option("--bug <BUG>", "print the log of an acceptance bug's fix (the portal keeps its last 20,000 characters)")
    .action(async (rawKey: string, flags: LogFlags, command: Command) => {
      const selectors = [flags.list, flags.archived, flags.phase, flags.bug].filter((value) => value !== undefined);
      if (selectors.length > 1) throw new CliError("Use one of --list, --archived, --phase and --bug.");
      const phase = flags.phase?.trim().toUpperCase();
      if (phase !== undefined && !LOGGED_PHASES.includes(phase)) throw new CliError(`Unknown phase ${phase}: one of ${LOGGED_PHASES.join(", ")}.`);
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const task = await requireTask(ctx.client, normalizeKey(rawKey));
      if (flags.list) await list(ctx, task);
      else if (flags.archived !== undefined) await printArchived(ctx, task, flags.archived);
      else if (phase !== undefined) await printPhase(ctx, task, phase);
      else if (flags.bug !== undefined) await printFixLog(ctx, task, normalizeKey(flags.bug));
      else await printCurrent(ctx, task);
    });
}

/** Log text as it goes to the terminal: without escape sequences, and without the newline `out` adds anyway. */
function show(ctx: Context, text: string): void {
  ctx.out(sanitize(text).replace(/\n$/, ""));
}

async function printCurrent(ctx: Context, task: DeliveryTaskResponse): Promise<void> {
  const read = await getLogSince(ctx.client, task.id, 0, undefined);
  if (ctx.json) printJson(ctx, read);
  else if (read.log) show(ctx, read.log);
  else ctx.err(`The log of ${task.phase} of ${task.issueKey} is empty.`);
}

/** The task's archived logs as the portal lists them. */
function archive(ctx: Context, task: DeliveryTaskResponse): Promise<ArchivedLogSummary[]> {
  return archivedLogs(ctx.client, task.id);
}

async function list(ctx: Context, task: DeliveryTaskResponse): Promise<void> {
  const summaries = await archive(ctx, task);
  if (ctx.json) printJson(ctx, summaries);
  else if (summaries.length === 0) ctx.out(`${task.issueKey} has no archived logs; its current log is ${task.phase}'s (\`cruise log ${task.issueKey}\`).`);
  else ctx.out(renderArchive(numberArchive(summaries), task.phase));
}

async function printArchived(ctx: Context, task: DeliveryTaskResponse, value: string): Promise<void> {
  const numbered = numberArchive(await archive(ctx, task));
  const picked = pickArchived(numbered, value);
  if (!picked) {
    const key = task.issueKey;
    throw new CliError(numbered.length ? `${key} has ${numbered.length} archived logs; \`cruise log ${key} --list\` numbers them.` : `${key} has no archived logs.`);
  }
  await printOne(ctx, task, picked);
}

/** Its own text, introduced on stderr by which log it is. */
async function printOne(ctx: Context, task: DeliveryTaskResponse, picked: NumberedLog): Promise<void> {
  const log = await archivedLog(ctx.client, task.id, picked.id);
  if (ctx.json) {
    printJson(ctx, log);
    return;
  }
  ctx.err(describeArchived(picked));
  show(ctx, log.log);
}

/** The current log while the task is in `phase` and has written something there; else `phase`'s newest archived log. */
async function printPhase(ctx: Context, task: DeliveryTaskResponse, phase: string): Promise<void> {
  if (task.phase === phase) {
    const read = await getLogSince(ctx.client, task.id, 0, undefined);
    if (read.log) {
      if (ctx.json) {
        printJson(ctx, read);
        return;
      }
      ctx.err(`${phase} · current`);
      show(ctx, read.log);
      return;
    }
  }
  const picked = latestOfPhase(numberArchive(await archive(ctx, task)), phase);
  if (!picked) throw new CliError(`${task.issueKey} has no log of ${phase}.`);
  await printOne(ctx, task, picked);
}

async function printFixLog(ctx: Context, task: DeliveryTaskResponse, bugKey: string): Promise<void> {
  const fix = (await bugFixes(ctx.client, task.id)).find((candidate) => candidate.bugKey === bugKey);
  if (!fix) throw new CliError(`${bugKey} has no fix on ${task.issueKey}. See \`cruise bugs ${task.issueKey}\`.`);
  if (ctx.json) printJson(ctx, fix);
  else if (fix.logOutput) show(ctx, fix.logOutput);
  else ctx.err(`The fix of ${bugKey} has no log yet.`);
}
