import type { Command } from "commander";
import { getTask, normalizeKey, qaRework, requestChanges, requireTask } from "../api/delivery.js";
import type { DeliveryTaskResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { changesPlan, preparing, reworkScope } from "../delivery/rules.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";
import { follow } from "../watch/follow.js";
import { addFeedbackFlags, readFeedback, type FeedbackFlags } from "./feedback.js";
import { addWatchFlags, parseLines, type WatchFlags } from "./watch.js";

export type ChangesFlags = WatchFlags & FeedbackFlags & { repo?: string[]; watch: boolean };

/** The task once the portal took the request, and the line that says so. */
interface Requested {
  task: DeliveryTaskResponse;
  line: string;
}

const collect = (value: string, previous: string[] = []) => [...previous, value];
const inRepos = (repos: string[] | undefined) => (repos ? ` in ${repos.join(", ")}` : "");

export function registerChanges(program: Command): void {
  addWatchFlags(
    addFeedbackFlags(
      program
        .command("changes")
        .description("Request changes on the current phase, like Request Changes → Changes by review on the task card")
        .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
        .option("--repo <name>", "only this repository, repeatable", collect)
        .option("--no-watch", "request the changes and return without watching"),
      "what must change (optional on the QA phases, where the latest Jira comments are used)",
    ),
  ).action(async (rawKey: string, flags: ChangesFlags, command: Command) => {
    const lines = parseLines(flags.lines);
    const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
    const key = normalizeKey(rawKey);
    const task = await requireTask(ctx.client, key);
    const feedback = await readFeedback(flags);
    const plan = changesPlan(task, { now: ctx.client.portalNow(), feedback });
    if (plan.kind === "refuse") throw new CliError(plan.message, plan.exitCode);
    const scope = reworkScope(task, flags.repo ?? []);
    if (scope.kind === "refuse") throw new CliError(scope.message, scope.exitCode);
    const { task: now, line } =
      plan.kind === "qa" ? await applyToPullRequests(ctx, task, feedback, scope.repos) : await runAgain(ctx, task, feedback ?? "", scope.repos);
    if (now.phaseStatus === "FAILED") {
      if (ctx.json) printJson(ctx, now);
      throw new CliError(`Requesting changes on ${now.phase} of ${key} failed; the end of its log says why (\`cruise watch ${key}\`).`);
    }
    if (!ctx.json) ctx.out(line);
    if (flags.watch) await follow(ctx, now, { log: flags.log, lines, expectStart: true });
    else if (ctx.json) printJson(ctx, now);
    else ctx.out(`Watch it with \`cruise watch ${key}\`.`);
  });
}

/** How many of `task`'s change requests on `phase` carry exactly `comment`. */
function requestsWith(task: DeliveryTaskResponse, phase: string, comment: string | undefined): number {
  return task.feedbackHistory.filter((entry) => entry.phase === phase && entry.comment === comment).length;
}

/**
 * Request Changes off the QA phases, then a re-read. Without a verdict (no answer in time, a lost answer, the proxy's
 * own 502/504) the change history decides: one more request with exactly this comment than before means it arrived.
 * Nothing shows otherwise, and the command says so rather than send it again.
 */
async function runAgain(ctx: Context, task: DeliveryTaskResponse, feedback: string, repos: string[] | undefined): Promise<Requested> {
  const key = task.issueKey;
  const before = requestsWith(task, task.phase, feedback);
  try {
    await requestChanges(ctx.client, task.id, feedback, repos);
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm the changes for ${task.phase} of ${key}; nothing shows they arrived. Check with \`cruise status ${key}\` before sending them again.`;
    const now = await recheck(() => getTask(ctx.client, task.id), uncertain);
    if (requestsWith(now, task.phase, feedback) <= before) throw new CliError(uncertain);
    return { task: now, line: `The portal did not confirm the request, but ${task.phase} of ${key} is re-running with your changes.` };
  }
  const now = await getTask(ctx.client, task.id);
  const preparingNow = preparing(now) ? "; the portal is preparing the workspaces" : "";
  return { task: now, line: `Requested changes on ${task.phase} of ${key}${inRepos(repos)}${preparingNow}.` };
}

/**
 * "Apply to PR" on a QA phase, then a re-read; the portal answers whether a session started. Without a verdict: with
 * feedback, one more request carrying it than before means the request arrived (and a running task, that it started);
 * without feedback, a task that runs now and did not before.
 */
async function applyToPullRequests(ctx: Context, task: DeliveryTaskResponse, feedback: string | undefined, repos: string[] | undefined): Promise<Requested> {
  const key = task.issueKey;
  const notStarted = `The portal did not start the QA rework of ${key}: no repository in scope has a pull request, or no session slot is free.`;
  const before = requestsWith(task, task.phase, feedback);
  let started: boolean;
  try {
    started = await qaRework(ctx.client, task.id, feedback, repos);
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm the QA rework of ${key}; it may still be starting. Check with \`cruise status ${key}\` before sending it again.`;
    const now = await recheck(() => getTask(ctx.client, task.id), uncertain);
    const arrived = feedback ? requestsWith(now, task.phase, feedback) > before : now.phaseStatus === "RUNNING" && task.phaseStatus !== "RUNNING";
    if (!arrived) throw new CliError(uncertain);
    if (now.phaseStatus !== "RUNNING") throw new CliError(notStarted);
    return { task: now, line: `The portal did not confirm the QA rework, but a session is running on ${now.phase} of ${key}.` };
  }
  if (!started) throw new CliError(notStarted);
  const source = feedback ? "your changes" : "the latest Jira comments";
  return { task: await getTask(ctx.client, task.id), line: `Applying ${source} to the pull requests of ${key}${inRepos(repos)}.` };
}
