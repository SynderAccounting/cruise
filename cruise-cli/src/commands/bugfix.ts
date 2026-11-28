import type { Command } from "commander";
import { bugFixes, fullReworkBugFix, normalizeKey, requestBugFixChanges, requireTask, retryBugFix, reworkBugFix } from "../api/delivery.js";
import type { BugFix, DeliveryTaskResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { fixPlan, fullReworkSummary, type FixAction } from "../delivery/bugfix.js";
import { CliError, outcomeUnknown, recheck } from "../errors.js";
import { confirmByTyping, terminal } from "./confirm.js";
import { addFeedbackFlags, readFeedback, type FeedbackFlags } from "./feedback.js";

export type BugfixFlags = FeedbackFlags & { yes?: boolean };

/** What the action is called in a line that says whether it arrived. */
const NOUNS: Record<FixAction, string> = { retry: "retry", rework: "rework", changes: "change request", "full-rework": "full rework" };

export function registerBugfix(program: Command): void {
  const bugfix = program.command("bugfix").description("Act on the fix of an acceptance bug, like the buttons of the Bugs tab on the task card");
  const withKeys = (command: Command) => command.argument("<KEY>", "the task's Jira key, e.g. ACME-2291").argument("<BUG>", "the bug's Jira key, e.g. ACME-2300");
  const run = (action: FixAction) => (rawKey: string, rawBug: string, flags: BugfixFlags, command: Command) => act(action, rawKey, rawBug, flags, command);

  withKeys(bugfix.command("retry").description("Run a failed fix again (Retry)")).action(run("retry"));
  addFeedbackFlags(
    withKeys(bugfix.command("rework").description("Start a merged fix over on a new -rN branch, from the latest Jira comments (Rework)")),
    "guidance for the new attempt",
  ).action(run("rework"));
  addFeedbackFlags(
    withKeys(
      bugfix.command("changes").description("Request changes on a fix: a session on its pull request, or on a merged fix a rework with them (Request changes)"),
    ),
    "what must change",
  ).action(run("changes"));
  addFeedbackFlags(
    withKeys(
      bugfix
        .command("full-rework")
        .description("Close a fix's open pull requests, delete their branches and start the fix over (Request changes → Full rework)"),
    ).option("--yes", "start over without asking"),
    "guidance for the fresh attempt",
  ).action(run("full-rework"));
}

async function act(action: FixAction, rawKey: string, rawBug: string, flags: BugfixFlags, command: Command): Promise<void> {
  if (action === "full-rework" && flags.file === "-" && !flags.yes) {
    throw new CliError("-F - reads the guidance from stdin, which leaves nothing to confirm with; add --yes.");
  }
  const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
  const key = normalizeKey(rawKey);
  const bugKey = normalizeKey(rawBug);
  const task = await requireTask(ctx.client, key);
  const feedback = action === "retry" ? undefined : await readFeedback(flags);
  const plan = fixPlan(key, bugKey, await fixOf(ctx, task, bugKey), action, { feedback });
  if (plan.kind === "refuse") throw new CliError(plan.message, plan.exitCode);
  if (action === "full-rework" && !flags.yes) await confirm(ctx, key, plan.fix);
  const { after, line } = await send(ctx, task, plan.fix, action, feedback);
  if (ctx.json) {
    printJson(ctx, after);
    return;
  }
  ctx.out(line);
  ctx.out(`See \`cruise bugs ${key}\` and \`cruise log ${key} --bug ${bugKey}\`.`);
}

async function fixOf(ctx: Context, task: DeliveryTaskResponse, bugKey: string): Promise<BugFix | undefined> {
  return (await bugFixes(ctx.client, task.id)).find((candidate) => candidate.bugKey === bugKey);
}

/** Says on stderr what a full rework of the fix does and asks for the bug key; without a terminal it refuses, and --yes is the way through. */
async function confirm(ctx: Context, key: string, fix: BugFix): Promise<void> {
  for (const line of fullReworkSummary(key, fix)) ctx.err(line);
  if (!terminal.interactive()) throw new CliError("Full rework of a fix closes its pull requests and deletes their branches; confirm it with --yes.");
  if (!(await confirmByTyping(fix.bugKey))) throw new CliError(`Full rework of the fix of ${fix.bugKey} cancelled.`);
}

/** How many of a fix's change requests are people's with exactly `comment`. */
function requestsWith(fix: BugFix, comment: string | undefined): number {
  return fix.feedback.filter((entry) => entry.source === "HUMAN" && entry.comment === comment).length;
}

/**
 * Whether the fix shows the action arrived: a retried fix left FAILED; a rework, a full rework or changes on a merged fix
 * started a new attempt; changes on a monitored fix left one more request with the comment.
 */
function arrived(action: FixAction, before: BugFix, after: BugFix, feedback: string | undefined): boolean {
  if (action === "retry") return after.status !== "FAILED";
  if (action === "changes" && before.status === "MONITORING") return requestsWith(after, feedback) > requestsWith(before, feedback);
  return after.reworkCount > before.reworkCount;
}

/** The line for an action the portal took, from the fix as it is now. */
function doneLine(action: FixAction, before: BugFix, after: BugFix): string {
  const bugKey = before.bugKey;
  const queued = `it is ${after.status} now, and fixes run one at a time.`;
  switch (action) {
    case "retry":
      return `Retrying the fix of ${bugKey}; ${queued}`;
    case "rework":
      return `Reworking the fix of ${bugKey} on a new branch (rework #${after.reworkCount}); ${queued}`;
    case "changes":
      return before.status === "MONITORING"
        ? `Requested changes on the fix of ${bugKey}: a session works on its pull request.`
        : `Reworking the fix of ${bugKey} with your changes on a new branch (rework #${after.reworkCount}); ${queued}`;
    case "full-rework":
      return `Started the fix of ${bugKey} over (rework #${after.reworkCount}); ${queued}`;
  }
}

/**
 * The action, then the fix read again. Without a verdict (no answer in time, a lost answer, the proxy's own 502/504) the
 * fix decides whether it arrived; anything else may still be on its way, and is said as such rather than sent again.
 */
async function send(
  ctx: Context,
  task: DeliveryTaskResponse,
  fix: BugFix,
  action: FixAction,
  feedback: string | undefined,
): Promise<{ after: BugFix; line: string }> {
  const { id, issueKey: key } = task;
  const bugKey = fix.bugKey;
  try {
    switch (action) {
      case "retry":
        await retryBugFix(ctx.client, id, bugKey);
        break;
      case "rework":
        if (!(await reworkBugFix(ctx.client, id, bugKey, feedback))) throw new CliError(`The portal has no fix of ${bugKey} to rework any more.`);
        break;
      case "changes":
        if (!(await requestBugFixChanges(ctx.client, id, bugKey, feedback ?? ""))) {
          throw new CliError(
            `The portal saved your request on the fix of ${bugKey} but could not start a session on its pull request now (no free workspace or session slot); try again later.`,
          );
        }
        break;
      case "full-rework":
        for (const warning of await fullReworkBugFix(ctx.client, id, bugKey, feedback)) ctx.err(`Warning: ${warning}`);
        break;
    }
  } catch (error) {
    if (!outcomeUnknown(error)) throw error;
    const uncertain = `The portal did not confirm the ${NOUNS[action]} of the fix of ${bugKey}; nothing shows it arrived. Check with \`cruise bugs ${key}\` before sending it again.`;
    const after = await recheck(() => fixOf(ctx, task, bugKey), uncertain);
    if (!after || !arrived(action, fix, after, feedback)) throw new CliError(uncertain);
    return { after, line: `The portal did not confirm the ${NOUNS[action]}, but the fix of ${bugKey} is ${after.status} now; fixes run one at a time.` };
  }
  const after = (await fixOf(ctx, task, bugKey)) ?? fix;
  return { after, line: doneLine(action, fix, after) };
}
