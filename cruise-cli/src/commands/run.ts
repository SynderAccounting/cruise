import type { Command } from "commander";
import { availableRepos, continuePhase, createTask, enqueue, findTask, getTask, normalizeKey, queuePosition, setRepos, startPhase } from "../api/delivery.js";
import type { DeliveryTaskResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { betweenRepos, preparing, startPlan } from "../delivery/rules.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";
import { follow } from "../watch/follow.js";
import { addWatchFlags, parseLines, type WatchFlags } from "./watch.js";

export type RunFlags = WatchFlags & { repo?: string[]; retry?: boolean; queue?: boolean; watch: boolean };

export interface RunOutcome {
  task: DeliveryTaskResponse;
  /** A phase is running or was asked to start, so there is something to watch. */
  started: boolean;
}

const collect = (value: string, previous: string[] = []) => [...previous, value];

export function registerRun(program: Command): void {
  addWatchFlags(
    program
      .command("run")
      .description("Start a task's current phase, importing the task from Jira when needed, and watch it")
      .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
      .option("--repo <name>", "repository for a task that has none yet, repeatable", collect)
      .option("--retry", "continue a failed or hung run (Retry & continue) instead of starting the phase over")
      .option(
        "--queue",
        "put a phase that has not run in the portal's queue instead of starting it now: it starts when a session slot is free, and only a start takes it off the queue",
      )
      .option("--no-watch", "start and return without watching"),
  ).action(async (rawKey: string, flags: RunFlags, command: Command) => {
    const lines = parseLines(flags.lines);
    if (flags.queue && flags.retry) throw new CliError("Use --queue or --retry, not both: the queue starts a phase afresh.");
    const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
    const { task, started } = await runTask(ctx, normalizeKey(rawKey), flags);
    if (started && flags.watch) {
      await follow(ctx, task, { log: flags.log, lines, expectStart: true });
    } else if (ctx.json) {
      printJson(ctx, task);
    } else if (started) {
      ctx.out(`Watch it with \`cruise watch ${task.issueKey}\`.`);
    }
  });
}

/**
 * `cruise run` up to where watching begins: find the task or import it from Jira, decide like the task card, give the
 * task repositories when it has none and is about to run, then start or continue its phase.
 */
export async function runTask(ctx: Context, key: string, flags: Pick<RunFlags, "repo" | "retry" | "queue">): Promise<RunOutcome> {
  const say = (line: string) => {
    if (!ctx.json) ctx.out(line);
  };
  let task = await findTask(ctx.client, key);
  if (!task) {
    task = await importTask(ctx, key);
    say(`Imported ${key} from Jira: ${task.summary ?? ""}`.trimEnd());
    if (task.repoTargets.length) say(`Repositories from Jira: ${task.repoTargets.map((repo) => repo.repo).join(", ")}.`);
  }
  // Decided before the repositories: a run that is refused, or only attaches, changes nothing on the task.
  const plan = startPlan(task, { retry: Boolean(flags.retry), now: ctx.client.portalNow() });
  if (plan.kind === "refuse") {
    if (plan.exitCode !== 0) throw new CliError(plan.message, plan.exitCode);
    say(plan.message);
    return { task, started: false };
  }
  if (plan.kind === "attach") {
    say(betweenRepos(task) ? `${task.phase} of ${key} is moving on to its next repository.` : `${task.phase} of ${key} is already running.`);
    return { task, started: true };
  }
  if (flags.queue) return queueTask(ctx, task, [...new Set(flags.repo ?? [])], say);
  task = await ensureRepos(ctx, task, [...new Set(flags.repo ?? [])], say);
  try {
    await (plan.kind === "continue" ? continuePhase : startPhase)(ctx.client, task.id);
  } catch (error) {
    if (plan.kind === "start" && noFreeSlot(error)) {
      throw new CliError(`${error.message} Queue it with \`cruise run ${key} --queue\`: the portal starts it when a slot is free.`, error.exitCode, error.status);
    }
    const now = await startingAnyway(ctx, task, error);
    say(`The portal did not confirm the start; ${task.phase} of ${key} may still be starting.`);
    return { task: now, started: true };
  }
  const now = await getTask(ctx.client, task.id);
  // The portal took the start, and the phase has failed already. It answers before preparing the start, and a
  // preparation that fails at once leaves the phase FAILED with the reason in its log; nothing runs that a watch could follow.
  if (now.phaseStatus === "FAILED") {
    if (ctx.json) printJson(ctx, now);
    throw new CliError(`${plan.kind === "continue" ? "Continuing" : "Starting"} ${now.phase} of ${key} failed; the end of its log says why (\`cruise watch ${key}\`).`);
  }
  say(startedLine(task, plan.kind, preparing(now)));
  return { task: now, started: true };
}

/** The portal refused a start because every session slot is in use. */
function noFreeSlot(error: unknown): error is CliError {
  return error instanceof CliError && error.status === 409 && error.message.includes("No free session slot");
}

/**
 * `run --queue`: the portal's queue instead of a start now. Its worker starts the oldest queued task that is PENDING when a
 * session slot is free, so a phase that failed would wait there for good; a task queued already keeps its place, which
 * queueing it again would give up. An enqueue that fails without a verdict (no answer in time, a lost answer, the proxy's
 * own 502/504) is decided by the task: queued now, or already started by the worker, means it arrived.
 */
async function queueTask(ctx: Context, task: DeliveryTaskResponse, wanted: string[], say: (line: string) => void): Promise<RunOutcome> {
  const { issueKey: key, phase } = task;
  if (task.phaseStatus !== "PENDING") {
    throw new CliError(
      `The queue starts phases that have not run, and ${phase} of ${key} failed. Continue it with \`cruise run ${key} --retry\`, or start it over with \`cruise run ${key}\`.`,
    );
  }
  const place = (n: number | null) => (n ? `, place ${n}` : "");
  if (task.queued) {
    say(`${phase} of ${key} is in the queue already${place(await queuePosition(ctx.client, task.id))}.`);
    return { task, started: true };
  }
  const withRepos = await ensureRepos(ctx, task, wanted, say);
  try {
    await enqueue(ctx.client, withRepos.id);
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm that it queued ${phase} of ${key}; nothing shows it did. Check with \`cruise status ${key}\` before queueing it again.`;
    const now = await recheck(() => getTask(ctx.client, withRepos.id), uncertain);
    if (now.phase === phase && now.phaseStatus === "RUNNING") {
      say(`The portal did not confirm the queueing, but ${phase} of ${key} has started already.`);
      return { task: now, started: true };
    }
    if (!now.queued) throw new CliError(uncertain);
    say(`The portal did not confirm the queueing, but ${phase} of ${key} is in the queue now${place(await queuePosition(ctx.client, now.id))}.`);
    return { task: now, started: true };
  }
  say(`Queued ${phase} of ${key}${place(await queuePosition(ctx.client, withRepos.id))}; the portal starts it when a session slot is free.`);
  return { task: await getTask(ctx.client, withRepos.id), started: true };
}

/** What `run` says once the portal took the start or continue: it answers before preparing the workspaces. */
function startedLine(task: DeliveryTaskResponse, kind: "start" | "continue", preparingNow: boolean): string {
  const { issueKey: key, phase } = task;
  if (kind === "continue") return preparingNow ? `Continuing ${phase} of ${key}; the portal is preparing the workspace.` : `Continuing ${phase} of ${key}.`;
  const repos = task.repoTargets.map((repo) => repo.repo).join(", ");
  return preparingNow ? `Starting ${phase} of ${key} on ${repos}; the portal is preparing the workspaces.` : `Started ${phase} of ${key} on ${repos}.`;
}

/**
 * `createTask`, and when it fails without a verdict (no answer in time, a lost answer, or the proxy's own 502/504
 * page) a look-up: a task the portal has after all was imported, and the run carries on with it. No task yet, or a
 * look-up that fails too, leaves the import unconfirmed, so say so rather than import again.
 */
async function importTask(ctx: Context, key: string): Promise<DeliveryTaskResponse> {
  try {
    return await createTask(ctx.client, key);
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm the import of ${key}; it may still be in progress. Check with \`cruise status ${key}\` before running it again.`;
    const found = await recheck(() => findTask(ctx.client, key), uncertain);
    // The portal imports in one transaction: until it commits, the task is not there to find.
    if (!found) throw new CliError(uncertain);
    return found;
  }
}

/**
 * After a start or continue that failed without a verdict (no answer in time, a lost answer, or the proxy's own
 * 502/504 page). A task that runs is treated as starting and watched. A FAILED task, the status a start from FAILED and a continue keep there while they prepare,
 * or a task that cannot be read again, may still be starting: say so rather than run it again. Anything else rethrows
 * the error.
 */
async function startingAnyway(ctx: Context, task: DeliveryTaskResponse, error: unknown): Promise<DeliveryTaskResponse> {
  if (!outcomeUnknown(error)) throw error;
  const key = task.issueKey;
  const uncertain = `The portal did not confirm the start; ${task.phase} of ${key} may still be starting. Check with \`cruise status ${key}\` in a minute before running it again.`;
  const now = await recheck(() => getTask(ctx.client, task.id), uncertain);
  if (now.phaseStatus === "RUNNING") return now;
  if (now.phaseStatus === "FAILED") throw new CliError(uncertain);
  throw error;
}

/** Gives a task without repositories the ones named with --repo; never changes the repositories a task has. */
async function ensureRepos(ctx: Context, task: DeliveryTaskResponse, wanted: string[], say: (line: string) => void): Promise<DeliveryTaskResponse> {
  const current = task.repoTargets.map((repo) => repo.repo);
  if (current.length > 0) {
    const same = wanted.length === 0 || (wanted.length === current.length && wanted.every((repo) => current.includes(repo)));
    if (!same) {
      throw new CliError(`${task.issueKey} already targets ${current.join(", ")}. Change its repositories in the portal: removing one closes its pull request.`);
    }
    return task;
  }
  if (wanted.length === 0) {
    // Only the hint needs the list: one that cannot be read leaves the names out, not the reason.
    const available = await availableRepos(ctx.client).catch(() => undefined);
    const choice = available?.length === 0 ? "No repositories are configured on the portal (Settings, Target repos)." : `Choose them with --repo${available ? `: ${available.join(", ")}` : ""}.`;
    throw new CliError(`${task.issueKey} has no repositories. ${choice}`);
  }
  await setRepos(ctx.client, task.id, wanted);
  say(`Repositories of ${task.issueKey}: ${wanted.join(", ")}.`);
  return getTask(ctx.client, task.id);
}
