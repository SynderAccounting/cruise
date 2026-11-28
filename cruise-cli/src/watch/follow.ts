import { getLogSince, getTask } from "../api/delivery.js";
import type { DeliveryTaskResponse } from "../api/types.js";
import { printJson, type Context } from "../context.js";
import { LogTail } from "./logTail.js";
import { watchTask, type WatchOptions, type WatchResult } from "./watcher.js";

export type FollowOptions = Pick<WatchOptions, "log" | "lines" | "expectStart">;

const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));
const wallClock = (at: number) => new Date(at).toTimeString().slice(0, 8);

/**
 * Watches a task for the commands that start or change something: polls the portal, stops on Ctrl+C (exit 130; the
 * task keeps running), prints the final task under --json, leaves the outcome in the exit code and answers it.
 */
export async function follow(ctx: Context, task: DeliveryTaskResponse, opts: FollowOptions): Promise<WatchResult> {
  const interrupt = () => {
    if (!ctx.json) ctx.out(`\nStopped watching ${task.issueKey}; the task keeps running.`);
    process.exit(130);
  };
  process.once("SIGINT", interrupt);
  // Only what is new travels: the tail asks the portal for what came since its last read.
  const log = new LogTail((after, epoch) => getLogSince(ctx.client, task.id, after, epoch));
  try {
    const result = await watchTask(
      task,
      { task: () => getTask(ctx.client, task.id), log: () => log.next() },
      { out: ctx.out, sleep, now: Date.now, portalNow: () => ctx.client.portalNow(), clock: wallClock },
      { ...opts, quiet: ctx.json },
    );
    if (ctx.json) printJson(ctx, result.task);
    process.exitCode = result.exitCode;
    return result;
  } finally {
    process.off("SIGINT", interrupt);
  }
}
