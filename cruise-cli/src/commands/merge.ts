import type { Command } from "commander";
import { deliveryConfig, getTask, mergeConflicts, normalizeKey, requireTask } from "../api/delivery.js";
import type { DeliveryTaskResponse, MergeConflictsResponse, RepoTargetInfo } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { mergePlan, prName } from "../delivery/rules.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";
import { follow } from "../watch/follow.js";
import { confirmYesNo, terminal } from "./confirm.js";
import { addWatchFlags, parseLines, type WatchFlags } from "./watch.js";

export type MergeFlags = WatchFlags & { repo?: string; yes?: boolean; watch: boolean };

export function registerMerge(program: Command): void {
  addWatchFlags(
    program
      .command("merge")
      .description("Merge the base branch into a task branch whose pull request has conflicts, like Merge conflicts on the task card")
      .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
      .option("--repo <name>", "the repository whose pull request to merge into (default: the one PR Info shows conflicts in)")
      .option("--yes", "merge without asking")
      .option("--no-watch", "start the merge and return without watching"),
  ).action(async (rawKey: string, flags: MergeFlags, command: Command) => {
    const lines = parseLines(flags.lines);
    const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
    const key = normalizeKey(rawKey);
    const task = await requireTask(ctx.client, key);
    const plan = mergePlan(task, { repo: flags.repo });
    if (plan.kind === "refuse") {
      if (plan.exitCode !== 0) throw new CliError(plan.message, plan.exitCode);
      if (ctx.json) printJson(ctx, task);
      else ctx.out(plan.message);
      return;
    }
    const { target } = plan;
    if (!flags.yes) await confirm(ctx, task, target);
    const merging = await merge(ctx, task, target);
    if ("message" in merging && !merging.started) {
      if (ctx.json) printJson(ctx, merging.task);
      else ctx.out(merging.message);
      return;
    }
    if (!ctx.json) ctx.out("message" in merging ? merging.message : `The portal did not confirm the merge, but a session is running on ${key}.`);
    if (!flags.watch) {
      if (ctx.json) printJson(ctx, merging.task);
      else ctx.out(`Watch it with \`cruise watch ${key}\`.`);
      return;
    }
    const result = await follow(ctx, merging.task, { log: flags.log, lines, expectStart: true });
    if (!ctx.json) ctx.out(prInfoAfter(result.task, target));
  });
}

/** Says on stderr what the merge does, as the card's dialog does, and asks; without a terminal it refuses, and --yes is the way through. */
async function confirm(ctx: Context, task: DeliveryTaskResponse, target: RepoTargetInfo): Promise<void> {
  const base = (await deliveryConfig(ctx.client).catch(() => undefined))?.baseBranch ?? "the base branch";
  ctx.err(`Merge conflicts in ${target.repo} of ${task.issueKey}:`);
  ctx.err(`  An agent session merges ${base} into ${target.branch}.`);
  ctx.err(`  In every conflict ${base} wins; the task's change is carried over on top only where it still fits. The session's log lists what it had to drop.`);
  ctx.err(`  The merge commit is pushed to ${prName(target)}. If the repository dismisses approvals on new commits, they have to be given again.`);
  if (!terminal.interactive()) throw new CliError("The base branch wins every conflict of a merge; confirm it with --yes.");
  if (!(await confirmYesNo("Merge?"))) throw new CliError(`Merge of ${target.repo} on ${task.issueKey} cancelled.`);
}

/**
 * `mergeConflicts`, and when it fails without a verdict (no answer in time, a lost answer, the proxy's own 502/504) a
 * re-read: the merge sets the task RUNNING before it starts anything, and nothing else could run on it (the plan refused a
 * running task), so a task that runs now is merging. Anything else may still be on its way, and is said as such rather
 * than merged again.
 */
async function merge(ctx: Context, task: DeliveryTaskResponse, target: RepoTargetInfo): Promise<MergeConflictsResponse | { task: DeliveryTaskResponse }> {
  const key = task.issueKey;
  try {
    return await mergeConflicts(ctx.client, task.id, target.repo);
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm the merge of ${target.repo} on ${key}; nothing shows it started. Check with \`cruise status ${key}\` before trying again.`;
    const now = await recheck(() => getTask(ctx.client, task.id), uncertain);
    if (now.phaseStatus !== "RUNNING") throw new CliError(uncertain);
    return { task: now };
  }
}

/**
 * What PR Info shows for the repository once the watch is over. A local merge reads GitHub again as its session ends; an
 * agent's round leaves that to the monitor's next pass, and right after a push GitHub may still be working it out.
 */
function prInfoAfter(task: DeliveryTaskResponse, target: RepoTargetInfo): string {
  const now = task.repoTargets.find((candidate) => candidate.repo === target.repo) ?? target;
  const pr = `${target.repo} ${prName(now)}`;
  if (now.prConflicts === false) return `PR Info: no merge conflicts in ${pr} now.`;
  if (now.prConflicts === true) return `PR Info still shows merge conflicts in ${pr}; the session's log says what stood in the way.`;
  return `PR Info does not know yet whether ${pr} merges cleanly; GitHub works it out after a push (\`cruise status ${task.issueKey}\` in a minute).`;
}
