import type { Command } from "commander";
import { normalizeKey, requireTask, taskSettings } from "../api/delivery.js";
import { createContext, printJson, type GlobalOptions } from "../context.js";
import { renderSettings } from "../render/settings.js";
import { sanitize } from "../watch/sanitize.js";

export type SettingsFlags = { history?: boolean };

export function registerSettings(program: Command): void {
  program
    .command("settings")
    .description("Show what a task runs on: the engine and model of each phase, the prompt templates, how they differ from the project's, and the history of its settings")
    .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
    .option("--history", "list every version of the task's settings, not the last 5")
    .action(async (rawKey: string, flags: SettingsFlags, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const task = await requireTask(ctx.client, normalizeKey(rawKey));
      const settings = await taskSettings(ctx.client, task.id);
      if (ctx.json) {
        printJson(ctx, settings);
        return;
      }
      // Engine and model names, user names and template hashes are text from the portal.
      ctx.out(sanitize(renderSettings(task.issueKey, settings, { allVersions: Boolean(flags.history) })));
    });
}
