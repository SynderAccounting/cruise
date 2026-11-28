import type { Command } from "commander";
import { normalizeKey, requireTask } from "../api/delivery.js";
import { createContext, type GlobalOptions } from "../context.js";
import { CliError } from "../errors.js";
import { follow } from "../watch/follow.js";

export type WatchFlags = { log: boolean; lines: string };

export function parseLines(value: string): number {
  const lines = Number(value);
  if (!Number.isInteger(lines) || lines < 0) throw new CliError("--lines must be a whole number, 0 or more");
  return lines;
}

/** The watch flags `run`, `watch` and `approve` share. */
export function addWatchFlags(command: Command): Command {
  return command
    .option("--no-log", "show phase and pull request events only, not the session log")
    .option("--lines <n>", "session log lines to show when attaching", "20");
}

export function registerWatch(program: Command): void {
  addWatchFlags(
    program
      .command("watch")
      .description("Follow a task's phases, pull requests and session log until it needs you")
      .argument("<KEY>", "Jira issue key, e.g. ACME-2291"),
  ).action(async (rawKey: string, flags: WatchFlags, command: Command) => {
    const lines = parseLines(flags.lines);
    const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
    const task = await requireTask(ctx.client, normalizeKey(rawKey));
    await follow(ctx, task, { log: flags.log, lines, expectStart: false });
  });
}
