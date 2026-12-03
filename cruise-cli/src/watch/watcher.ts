import type { DeliveryTaskResponse } from "../api/types.js";
import { externalPhase, preparing } from "../delivery/rules.js";
import { CliError } from "../errors.js";
import { phaseLine, taskEvents } from "./events.js";
import { LogFollower, type LogUpdate } from "./logFollower.js";
import { oneLine, sanitize } from "./sanitize.js";
import { verdict, type Verdict } from "./verdict.js";

/** The web card re-reads the task every 10 s and the log every 5 s; the CLI reads both every 5 s. */
export const POLL_MS = 5_000;
/** Polls failing for this long end the watch; shorter outages are ridden out. */
export const GIVE_UP_MS = 300_000;

/** The line the portal starts each repository's session with in the log. */
const SESSION_START = "=== SESSION START";
/** The line a start the portal prepares on a worker begins with in the log, naming the repositories. */
const PREPARING = "--- preparing:";

/** `externalRun.state` values that end the run; every other state (RUNNING, …) is still live. */
const TERMINAL_RUN_STATES = new Set(["COMPLETED", "FAILED", "ABANDONED"]);

export interface WatchSource {
  task(): Promise<DeliveryTaskResponse>;
  log(): Promise<string>;
}

export interface WatchIo {
  out(line: string): void;
  sleep(ms: number): Promise<void>;
  /** The local clock, for how long things have taken. */
  now(): number;
  /** The portal's clock (`ApiClient.portalNow`), for comparing with the timestamps it writes. */
  portalNow(): number;
  /** Wall-clock time for event lines, e.g. "14:05:09". */
  clock(at: number): string;
}

export interface WatchOptions {
  /** Follow the session log as well as the task's events. */
  log: boolean;
  /** Session log lines shown when attaching. */
  lines: number;
  /** The command just started a phase, so a short PENDING is expected. */
  expectStart: boolean;
  /** --json: print nothing and read no log; the command prints the final task. */
  quiet: boolean;
}

export interface WatchResult extends Verdict {
  task: DeliveryTaskResponse;
}

/**
 * Re-reads a task and its log until the task finishes, fails or waits for a person, printing what changed. The
 * portal pushes no status events, so this polls the way the web card does.
 */
export async function watchTask(initial: DeliveryTaskResponse, source: WatchSource, io: WatchIo, opts: WatchOptions): Promise<WatchResult> {
  // Portal text and an agent's raw output reach the terminal only through here.
  const say = (line: string) => {
    if (!opts.quiet) io.out(sanitize(line));
  };
  const event = (line: string) => say(`${io.clock(io.now())}  ${oneLine(line)}`);
  const showLog = (lines: string[]) => lines.forEach((line) => say(`  ${line}`));
  const following = opts.log && !opts.quiet;
  const follower = new LogFollower(opts.lines);
  /** The follower has taken its first snapshot of the log. */
  let attached = false;

  let task = initial;
  let failingSince: number | undefined;
  /** A failed read: a refused sign-in or a deleted task ends the watch, anything else is ridden out for a while. */
  const readFailed = (error: unknown) => {
    // AuthRequiredError, or the portal refusing CRUISE_TOKEN: polling again cannot help.
    if (error instanceof CliError && error.exitCode === 2) throw error;
    if (error instanceof CliError && error.status === 404) throw new CliError(`${task.issueKey} is no longer in the portal.`);
    if (failingSince === undefined) {
      failingSince = io.now();
      event(`${error instanceof Error ? error.message : String(error)}; retrying`);
    } else if (io.now() - failingSince >= GIVE_UP_MS) {
      throw error;
    }
  };

  say(`Watching ${task.issueKey} · ${header(task)} · Ctrl+C stops watching, not the task`);
  if (following) {
    try {
      showLog(follower.start(await source.log()));
      attached = true;
    } catch (error) {
      readFailed(error);
    }
  }

  let since = io.now();
  let moved = false;
  /** The task was just read; after a failed poll it may be long out of date, so it decides nothing. */
  let fresh = true;
  for (;;) {
    const now = io.now();
    const stop = fresh ? verdict(task, { heldMs: now - since, expectStart: opts.expectStart, moved, now: io.portalNow() }) : null;
    if (stop) {
      if (attached) showLog(follower.flush());
      say(stop.message);
      return { task, ...stop };
    }
    await io.sleep(POLL_MS);
    let next: DeliveryTaskResponse;
    let log = "";
    try {
      next = await source.task();
      if (following) log = await source.log();
    } catch (error) {
      readFailed(error);
      fresh = false;
      continue;
    }
    fresh = true;
    if (failingSince !== undefined) {
      failingSince = undefined;
      event("connection restored");
    }
    let update: LogUpdate = { lines: [], restarted: false };
    if (following) {
      update = attached ? follower.next(log) : { lines: follower.start(log), restarted: false };
      attached = true;
    }
    const events = taskEvents(task, next);
    const printEvents = () => events.forEach((line) => event(line));
    const wasRunning = task.phaseStatus === "RUNNING";
    const running = next.phaseStatus === "RUNNING";
    // A start shows twice, both RUNNING: accepted and being prepared, then its session launched.
    const starting = running && (!wasRunning || next.currentRepoIndex !== task.currentRepoIndex || preparing(next) !== preparing(task));
    if (update.restarted) {
      // A replaced log belongs after the line that replaced it.
      printEvents();
      showLog(update.lines);
    } else if (starting) {
      // A preparation or a session starts: what came before it, then the line announcing it, then what it wrote from its
      // first line on.
      const first = preparing(next) ? PREPARING : SESSION_START;
      const at = update.lines.findIndex((line) => line.startsWith(first));
      const cut = at < 0 ? update.lines.length : at;
      showLog(update.lines.slice(0, cut));
      printEvents();
      showLog(update.lines.slice(cut));
    } else if (wasRunning && !running) {
      // The session's last words, down to its "session ended" line, which has no newline, before its new status.
      showLog(update.lines);
      if (attached) showLog(follower.flush());
      printEvents();
    } else {
      showLog(update.lines);
      printEvents();
    }
    const phaseMoved = next.phase !== task.phase || next.phaseStatus !== task.phaseStatus;
    // A task that leaves the queue is being started: its PENDING gets a start's grace from then, however long it waited.
    const queueMoved = next.queued !== task.queued;
    if (phaseMoved || queueMoved) moved = true;
    if (phaseMoved || queueMoved || next.currentRepoIndex !== task.currentRepoIndex) since = io.now();
    task = next;
  }
}

/** The phase line, plus "queued" and the external agent's run while it waits for an agent or is being worked on. */
function header(task: DeliveryTaskResponse): string {
  const parts = [phaseLine(task)];
  if (task.queued) parts.push("queued");
  const run = task.externalRun;
  if (run && externalPhase(task) && !TERMINAL_RUN_STATES.has(run.state)) {
    parts.push(`external ${run.state}${run.agent ? ` by ${run.agent}` : ""}`);
  }
  return parts.join(" · ");
}
