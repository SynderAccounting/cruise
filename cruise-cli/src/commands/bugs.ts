import type { Command } from "commander";
import { bugFixes, normalizeKey, requireTask, taskBugs } from "../api/delivery.js";
import { createContext, printJson, type GlobalOptions } from "../context.js";
import { renderBugs } from "../render/bugs.js";
import { sanitize } from "../watch/sanitize.js";

export function registerBugs(program: Command): void {
  program
    .command("bugs")
    .description("List a task's acceptance bugs and their fixes, like the Bugs tab on the task card")
    .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
    .action(async (rawKey: string, _flags: unknown, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const task = await requireTask(ctx.client, normalizeKey(rawKey));
      const [bugs, fixes] = await Promise.all([taskBugs(ctx.client, task.id), bugFixes(ctx.client, task.id)]);
      if (ctx.json) printJson(ctx, { bugs, fixes });
      // Summaries come from Jira.
      else ctx.out(sanitize(renderBugs(task.issueKey, bugs, fixes)));
    });
}
