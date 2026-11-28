import type { Command } from "commander";
import { fullRework, getLog, getTask, normalizeKey, requireTask } from "../api/delivery.js";
import type { DeliveryTaskResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { reworkSummary } from "../delivery/rework.js";
import { preparing, reworkPlan, reworkScope } from "../delivery/rules.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";
import { follow } from "../watch/follow.js";
import { confirmByTyping, terminal } from "./confirm.js";
import { addFeedbackFlags, readFeedback, type FeedbackFlags } from "./feedback.js";
import { addWatchFlags, parseLines, type WatchFlags } from "./watch.js";

export type ReworkFlags = WatchFlags & FeedbackFlags & { from?: string; repo?: string[]; yes?: boolean; watch: boolean };

/** The task once the rework went through, the line that says so, and whether that was learnt after the answer was lost. */
interface StartedOver {
  task: DeliveryTaskResponse;
  line: string;
  late: boolean;
}

const collect = (value: string, previous: string[] = []) => [...previous, value];

export function registerRework(program: Command): void {
  addWatchFlags(
    addFeedbackFlags(
      program
        .command("rework")
        .description("Start a task over from a phase, like Request Changes → Full rework on the task card: closes its pull requests and deletes its branches")
        .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
        .option(
          "--from <phase>",
          "the phase to start over from: the current one or an earlier one of RESEARCH, DESIGN, PLAN and IMPLEMENT (default IMPLEMENT, or the current phase before the task reaches it)",
        )
        .option("--repo <name>", "only this repository, repeatable; the others keep their pull request and branch", collect)
        .option("--yes", "start over without asking")
        .option("--no-watch", "start over and return without watching"),
      "guidance for the fresh attempt",
    ),
  ).action(async (rawKey: string, flags: ReworkFlags, command: Command) => {
    const lines = parseLines(flags.lines);
    if (flags.file === "-" && !flags.yes) throw new CliError("-F - reads the guidance from stdin, which leaves nothing to confirm with; add --yes.");
    const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
    const key = normalizeKey(rawKey);
    const task = await requireTask(ctx.client, key);
    const plan = reworkPlan(task, { from: flags.from });
    if (plan.kind === "refuse") throw new CliError(plan.message, plan.exitCode);
    const scope = reworkScope(task, flags.repo ?? []);
    if (scope.kind === "refuse") throw new CliError(scope.message, scope.exitCode);
    const guidance = await readFeedback(flags);
    if (!flags.yes) await confirm(ctx, task, plan.from, scope.repos);
    const { task: now, line, late } = await startOver(ctx, task, plan.from, guidance, scope.repos);
    // After a lost answer a PENDING task may be just before its relaunch: the watch's grace tells.
    if (now.phaseStatus === "FAILED" || (now.phaseStatus === "PENDING" && !late)) {
      if (ctx.json) printJson(ctx, now);
      throw new CliError(
        now.phaseStatus === "PENDING"
          ? `${key} was reset to ${plan.from}, but ${plan.from} did not start again. Start it with \`cruise run ${key}\`.`
          : `Starting ${plan.from} of ${key} again failed; the end of its log says why (\`cruise watch ${key}\`).`,
      );
    }
    if (!ctx.json) ctx.out(line);
    if (flags.watch) await follow(ctx, now, { log: flags.log, lines, expectStart: true });
    else if (ctx.json) printJson(ctx, now);
    else ctx.out(`Watch it with \`cruise watch ${key}\`.`);
  });
}

/** Says on stderr what the rework will do and asks for the key; without a terminal it refuses, and --yes is the way through. */
async function confirm(ctx: Context, task: DeliveryTaskResponse, from: string, repos: string[] | undefined): Promise<void> {
  for (const line of reworkSummary(task, from, repos)) ctx.err(line);
  if (!terminal.interactive()) throw new CliError("Full rework deletes pull requests and branches; confirm it with --yes.");
  if (!(await confirmByTyping(task.issueKey))) throw new CliError(`Full rework of ${task.issueKey} cancelled.`);
}

/**
 * `fullRework`, its warnings on stderr, and a re-read. Without a verdict (no answer in time, the likely case for a big
 * task whose teardown outlasts the proxy; a lost answer; the proxy's own 502/504) the log decides: the rework replaces it
 * with its own first line, so a task in `from` whose log starts with that line, when it did not before the request, was
 * started over. Anything else may still be in progress; sending it again would throw the new attempt away too, so the
 * command says so instead.
 */
async function startOver(
  ctx: Context,
  task: DeliveryTaskResponse,
  from: string,
  guidance: string | undefined,
  repos: string[] | undefined,
): Promise<StartedOver> {
  const key = task.issueKey;
  const marker = `--- FULL REWORK from ${from}`;
  const markedBefore = (await getLog(ctx.client, task.id)).startsWith(marker);
  let warnings: string[];
  try {
    warnings = await fullRework(ctx.client, task.id, { fromPhase: from, comment: guidance, repos });
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm the full rework of ${key}; it may still be in progress. Check with \`cruise status ${key}\` in a minute — running it again would throw the new attempt away too.`;
    const now = await recheck(() => getTask(ctx.client, task.id), uncertain);
    const log = await recheck(() => getLog(ctx.client, task.id), uncertain);
    if (markedBefore || now.phase !== from || !log.startsWith(marker)) throw new CliError(uncertain);
    return { task: now, line: `The portal did not confirm the full rework, but ${key} was reset to ${from}; any warnings it had were lost with the answer.`, late: true };
  }
  for (const warning of warnings) ctx.err(`Warning: ${warning}`);
  const now = await getTask(ctx.client, task.id);
  const where = `${repos ? ` in ${repos.join(", ")}` : ""}${preparing(now) ? "; the portal is preparing the workspaces" : ""}`;
  return { task: now, line: `Started ${key} over from ${from}${where}.`, late: false };
}
