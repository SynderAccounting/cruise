import { describe, expect, it } from "vitest";
import type { DeliveryTaskResponse, ExternalRunInfo } from "../src/api/types.js";
import { HANDOVER_STALE_MS } from "../src/delivery/rules.js";
import { AuthRequiredError, CliError } from "../src/errors.js";
import { START_GRACE_MS } from "../src/watch/verdict.js";
import { POLL_MS, watchTask, type WatchOptions } from "../src/watch/watcher.js";
import { task } from "./fixtures.js";

/** A portal that answers the scripted snapshots in order, then keeps repeating the last one. */
function portal(tasks: Array<DeliveryTaskResponse | Error>, logs: Array<string | Error> = [""]) {
  let t = 0;
  let l = 0;
  const answer = <T>(script: Array<T | Error>, i: number): T => {
    const next = script[Math.min(i, script.length - 1)];
    if (next instanceof Error) throw next;
    return next;
  };
  return {
    logReads: () => l,
    source: {
      task: async () => answer(tasks, t++),
      log: async () => answer(logs, l++),
    },
  };
}

/** The fixture's last activity. The fake clock starts there, so a session the snapshots show as ended ended just now. */
const sessionEnded = Date.parse(task().lastActivityAt!);

function terminal() {
  let clock = sessionEnded;
  const lines: string[] = [];
  return {
    lines,
    now: () => clock,
    io: {
      out: (line: string) => {
        lines.push(line);
      },
      sleep: async (ms: number) => {
        clock += ms;
      },
      now: () => clock,
      portalNow: () => clock,
      clock: () => "12:00:00",
    },
  };
}

const options: WatchOptions = { log: true, lines: 20, expectStart: false, quiet: false };
const running = task({ currentRepoIndex: 1 });
const waiting = task({ currentRepoIndex: 1, phaseStatus: "WAITING_APPROVAL" });
const approvalHint =
  "IMPLEMENT of ACME-2291 is waiting for your approval: `cruise approve ACME-2291 --run-next` starts the next phase, `cruise approve ACME-2291` only approves.";
/** A start is RUNNING with this set until its session launches. */
const preparingSince = "2026-10-02T11:33:00Z";

describe("watchTask", () => {
  it("follows a run to its approval: log lines, then events, then what to do next", async () => {
    const { source } = portal([running, waiting], ["a\n", "a\nb\n"]);
    const { io, lines } = terminal();

    const result = await watchTask(running, source, io, options);

    expect(result).toMatchObject({ exitCode: 0, task: { phaseStatus: "WAITING_APPROVAL" } });
    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · repo 2 of 2 · Ctrl+C stops watching, not the task",
      "  a",
      "  b",
      "12:00:00  IMPLEMENT · WAITING_APPROVAL",
      approvalHint,
    ]);
  });

  it("prints a replaced log after the phase line that replaced it", async () => {
    const review = task({ phase: "REVIEW", phaseStatus: "RUNNING", currentRepoIndex: 0 });
    const reviewDone = task({ phase: "REVIEW", phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 1 });
    const { source } = portal([review, reviewDone], ["implement\n", "review\n"]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, options);

    expect(lines.slice(1, 5)).toEqual(["  implement", "12:00:00  REVIEW · RUNNING · repo 1 of 2", "  --- log restarted ---", "  review"]);
  });

  it("prints a new session's log after the event that announces it", async () => {
    const first = "=== SESSION START: core (IMPLEMENT) === 2026-10-03 12:00:00 UTC\nwork\n";
    const second = `${first}\n--- Claude session ended (exit code: 0) ---\n=== SESSION START: web (IMPLEMENT) === 2026-10-03 12:05:07 UTC\nGitHub: kate\n`;
    const { source } = portal([running, waiting], [first, second]);
    const { io, lines } = terminal();

    await watchTask(task(), source, io, options);

    expect(lines.slice(0, 8)).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · repo 1 of 2 · Ctrl+C stops watching, not the task",
      "  === SESSION START: core (IMPLEMENT) === 2026-10-03 12:00:00 UTC",
      "  work",
      "  ",
      "  --- Claude session ended (exit code: 0) ---",
      "12:00:00  IMPLEMENT · RUNNING · repo 2 of 2",
      "  === SESSION START: web (IMPLEMENT) === 2026-10-03 12:05:07 UTC",
      "  GitHub: kate",
    ]);
  });

  it("prints the session's unfinished last line before the status it ended in", async () => {
    const { source } = portal([waiting], ["work\n", "work\ndone\n\n--- Claude session ended (exit code: 0) ---"]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, options);

    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · repo 2 of 2 · Ctrl+C stops watching, not the task",
      "  work",
      "  done",
      "  ",
      "  --- Claude session ended (exit code: 0) ---",
      "12:00:00  IMPLEMENT · WAITING_APPROVAL",
      approvalHint,
    ]);
  });

  it("shows a start the portal prepares first: preparing, then its session, then the approval", async () => {
    const single = { repoTargets: [task().repoTargets[0]] };
    const prepared = "\n--- preparing: core ---\n";
    const session = `${prepared}\n=== SESSION START: core (IMPLEMENT) === 2026-10-03 12:00:05 UTC\nwork\n`;
    const { source } = portal(
      [task(single), task({ ...single, phaseStatus: "WAITING_APPROVAL" })],
      [prepared, session, `${session}\n--- Claude session ended (exit code: 0) ---`],
    );
    const { io, lines } = terminal();

    const result = await watchTask(task({ ...single, preparingSince }), source, io, { ...options, expectStart: true });

    expect(result).toMatchObject({ exitCode: 0, task: { phaseStatus: "WAITING_APPROVAL" } });
    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · preparing · Ctrl+C stops watching, not the task",
      "  ",
      "  --- preparing: core ---",
      "  ",
      "12:00:00  IMPLEMENT · RUNNING",
      "  === SESSION START: core (IMPLEMENT) === 2026-10-03 12:00:05 UTC",
      "  work",
      "  ",
      "  --- Claude session ended (exit code: 0) ---",
      "12:00:00  IMPLEMENT · WAITING_APPROVAL",
      approvalHint,
    ]);
  });

  it("shows the next repository's start being prepared between two sessions", async () => {
    const first = "\n--- preparing: core, web ---\n\n=== SESSION START: core (IMPLEMENT) === 2026-10-03 12:00:05 UTC\ncore work\n";
    const ended = `${first}\n--- Claude session ended (exit code: 0) ---`;
    const handedOver = `${ended}\n--- preparing: core, web ---\n`;
    const second = `${handedOver}\n=== SESSION START: web (IMPLEMENT) === 2026-10-03 12:01:00 UTC\nui work\n`;
    const { source } = portal(
      [task({ phaseStatus: "WAITING_APPROVAL" }), task({ currentRepoIndex: 1, preparingSince }), running, waiting],
      [first, ended, handedOver, second],
    );
    const { io, lines } = terminal();

    const result = await watchTask(task(), source, io, { ...options, lines: 0 });

    expect(result).toMatchObject({ exitCode: 0, task: { currentRepoIndex: 1, phaseStatus: "WAITING_APPROVAL" } });
    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · repo 1 of 2 · Ctrl+C stops watching, not the task",
      "  ",
      "  --- Claude session ended (exit code: 0) ---",
      "12:00:00  IMPLEMENT · repo 1 of 2 finished",
      "12:00:00  IMPLEMENT · RUNNING · preparing",
      "  --- preparing: core, web ---",
      "  ",
      "12:00:00  IMPLEMENT · RUNNING · repo 2 of 2",
      "  === SESSION START: web (IMPLEMENT) === 2026-10-03 12:01:00 UTC",
      "  ui work",
      "12:00:00  IMPLEMENT · WAITING_APPROVAL",
      approvalHint,
    ]);
  });

  it("ends a start whose preparation failed with the failure message, after the log line that says why", async () => {
    const prepared = "\n--- preparing: core, web ---\n";
    const { source } = portal([task({ phaseStatus: "FAILED" })], [prepared, `${prepared}\n--- start failed: git fetch of core timed out ---\n`]);
    const { io, lines } = terminal();

    const result = await watchTask(task({ preparingSince }), source, io, { ...options, expectStart: true });

    expect(result).toMatchObject({ exitCode: 1, task: { phaseStatus: "FAILED" } });
    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · preparing · Ctrl+C stops watching, not the task",
      "  ",
      "  --- preparing: core, web ---",
      "  ",
      "  --- start failed: git fetch of core timed out ---",
      "12:00:00  IMPLEMENT · FAILED",
      "IMPLEMENT of ACME-2291 failed. Continue the failed run with `cruise run ACME-2291 --retry`, or start it over with `cruise run ACME-2291`.",
    ]);
  });

  it("waits through a short PENDING after a start", async () => {
    const pending = task({ phaseStatus: "PENDING" });
    const { source } = portal([pending, running, waiting]);
    const { io } = terminal();

    const result = await watchTask(pending, source, io, { ...options, expectStart: true });

    expect(result.exitCode).toBe(0);
    expect(result.task.phaseStatus).toBe("WAITING_APPROVAL");
  });

  describe("a task that leaves the queue", () => {
    const queued = task({ phaseStatus: "PENDING", queued: true });
    const leftTheQueue = task({ phaseStatus: "PENDING", queued: false });

    it("is watched on to its start: a PENDING out of the queue is a start on its way", async () => {
      const { source } = portal([leftTheQueue, running, waiting]);
      const { io, lines } = terminal();

      const result = await watchTask(queued, source, io, { ...options, log: false });

      expect(result).toMatchObject({ exitCode: 0, task: { phaseStatus: "WAITING_APPROVAL" } });
      expect(lines).toEqual([
        "Watching ACME-2291 · IMPLEMENT · PENDING · queued · Ctrl+C stops watching, not the task",
        "12:00:00  left the queue",
        "12:00:00  IMPLEMENT · RUNNING · repo 2 of 2",
        "12:00:00  IMPLEMENT · WAITING_APPROVAL",
        approvalHint,
      ]);
    });

    it("gets the grace of a start from when it left, however long it waited in the queue", async () => {
      const pastTheGrace = Array.from({ length: START_GRACE_MS / POLL_MS + 1 }, () => queued);
      const { source } = portal([...pastTheGrace, leftTheQueue, running, waiting]);
      const { io } = terminal();

      const result = await watchTask(queued, source, io, { ...options, log: false, expectStart: true });

      expect(result).toMatchObject({ exitCode: 0, task: { phaseStatus: "WAITING_APPROVAL" } });
    });

    it("ends as a start that never came once the grace is over", async () => {
      const { source } = portal([leftTheQueue]);
      const { io, lines, now } = terminal();
      const left = now() + POLL_MS;

      const result = await watchTask(queued, source, io, { ...options, log: false });

      expect(result).toMatchObject({ exitCode: 1, message: "IMPLEMENT of ACME-2291 has not started. Start it with `cruise run ACME-2291`." });
      expect(now() - left).toBeGreaterThanOrEqual(START_GRACE_MS);
      expect(lines.at(-1)).toBe("IMPLEMENT of ACME-2291 has not started. Start it with `cruise run ACME-2291`.");
    });
  });

  it("keeps watching while the portal hands the phase over to its next repository, however long the settle", async () => {
    // The first repository's session ended at the fixture's last activity; the hand-over takes two minutes.
    const between = task({ phaseStatus: "WAITING_APPROVAL" });
    const { source } = portal([...Array.from({ length: 24 }, () => between), running, waiting]);
    const { io, lines } = terminal();

    const result = await watchTask(task(), source, io, options);

    expect(result).toMatchObject({ exitCode: 0, task: { currentRepoIndex: 1, phaseStatus: "WAITING_APPROVAL" } });
    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · repo 1 of 2 · Ctrl+C stops watching, not the task",
      "12:00:00  IMPLEMENT · repo 1 of 2 finished",
      "12:00:00  IMPLEMENT · RUNNING · repo 2 of 2",
      "12:00:00  IMPLEMENT · WAITING_APPROVAL",
      approvalHint,
    ]);
  });

  it("judges a hand-over by the portal's clock: a local clock ten minutes ahead does not make it stale", async () => {
    const between = task({ phaseStatus: "WAITING_APPROVAL" });
    const { source } = portal([...Array.from({ length: 24 }, () => between), running, waiting]);
    const { io, lines } = terminal();
    const portalClock = io.now;
    const aheadLocally = { ...io, now: () => portalClock() + 600_000, portalNow: portalClock };

    const result = await watchTask(task(), source, aheadLocally, options);

    expect(result).toMatchObject({ exitCode: 0, task: { currentRepoIndex: 1, phaseStatus: "WAITING_APPROVAL" } });
    expect(lines).toContain("12:00:00  IMPLEMENT · RUNNING · repo 2 of 2");
  });

  it("stops with the approval hint once a hand-over the portal never finished is stale", async () => {
    const { source } = portal([task({ phaseStatus: "WAITING_APPROVAL" })]);
    const { io, lines, now } = terminal();

    const result = await watchTask(task(), source, io, options);

    expect(result).toMatchObject({ exitCode: 0, task: { currentRepoIndex: 0, phaseStatus: "WAITING_APPROVAL" } });
    expect(now() - sessionEnded).toBeGreaterThanOrEqual(HANDOVER_STALE_MS);
    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · repo 1 of 2 · Ctrl+C stops watching, not the task",
      "12:00:00  IMPLEMENT · repo 1 of 2 finished",
      approvalHint,
    ]);
  });

  it("ends a failed phase with exit 1", async () => {
    const { source } = portal([task({ currentRepoIndex: 1, phaseStatus: "FAILED" })]);
    const { io, lines } = terminal();

    const result = await watchTask(running, source, io, options);

    expect(result.exitCode).toBe(1);
    expect(lines).toContain("12:00:00  IMPLEMENT · FAILED");
  });

  it("ends a QA hand-over that failed with its reason and exit 1, not as a review waiting for approval", async () => {
    const review = { phase: "REVIEW", currentRepoIndex: 1 };
    const handingOver = task({ ...review, jiraHandover: { state: "RUNNING", startedAt: "2026-10-02T11:30:00Z", finishedAt: null, error: null } });
    const failed = task({
      ...review,
      phaseStatus: "WAITING_APPROVAL",
      jiraHandover: { state: "FAILED", startedAt: "2026-10-02T11:30:00Z", finishedAt: "2026-10-02T11:31:00Z", error: "Jira refused Notes for QA" },
    });
    const { source } = portal([failed]);
    const { io, lines } = terminal();

    const result = await watchTask(handingOver, source, io, { ...options, log: false });

    expect(result).toMatchObject({ exitCode: 1, task: { phaseStatus: "WAITING_APPROVAL" } });
    expect(lines).toEqual([
      "Watching ACME-2291 · REVIEW · RUNNING · repo 2 of 2 · Ctrl+C stops watching, not the task",
      "12:00:00  REVIEW · WAITING_APPROVAL",
      "12:00:00  problem · QA hand-over: Jira refused Notes for QA",
      "The QA hand-over of ACME-2291 failed: Jira refused Notes for QA — REVIEW waits for approval. Retry it with `cruise approve ACME-2291`, or fill the fields in by hand on the card.",
    ]);
  });

  it("shows a queued task and an external agent's run in the header", async () => {
    const claimed: ExternalRunInfo = { kind: "IMPLEMENT", state: "CLAIMED", agent: "Forge", requiredAgent: null, attempt: 1, mode: "INITIAL", source: null };
    const header = async (initial: DeliveryTaskResponse) => {
      const { io, lines } = terminal();
      await watchTask(initial, portal([task({ phase: "DONE", phaseStatus: "COMPLETED" })]).source, io, options);
      return lines[0];
    };

    expect(await header(task({ phaseStatus: "PENDING", queued: true }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · PENDING · queued · Ctrl+C stops watching, not the task",
    );
    expect(await header(task({ externalRun: claimed }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · RUNNING · external CLAIMED by Forge · Ctrl+C stops watching, not the task",
    );
    expect(await header(task({ externalRun: { ...claimed, state: "PENDING", agent: null } }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · RUNNING · external PENDING · Ctrl+C stops watching, not the task",
    );
    // Every non-terminal state is shown, not just PENDING and CLAIMED.
    expect(await header(task({ externalRun: { ...claimed, state: "ASSIGNED" } }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · RUNNING · external ASSIGNED by Forge · Ctrl+C stops watching, not the task",
    );
    expect(await header(task({ externalRun: { ...claimed, state: "RUNNING" } }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · RUNNING · external RUNNING by Forge · Ctrl+C stops watching, not the task",
    );
    expect(await header(task({ phaseStatus: "WAITING_APPROVAL", externalRun: { ...claimed, state: "COMPLETED" } }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · WAITING_APPROVAL · Ctrl+C stops watching, not the task",
    );
    expect(await header(task({ phaseStatus: "FAILED", externalRun: { ...claimed, state: "FAILED" } }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · FAILED · Ctrl+C stops watching, not the task",
    );
    expect(await header(task({ phaseStatus: "FAILED", externalRun: { ...claimed, state: "ABANDONED" } }))).toBe(
      "Watching ACME-2291 · IMPLEMENT · FAILED · Ctrl+C stops watching, not the task",
    );
  });

  it("strips escape sequences and control characters from what it prints", async () => {
    const flagged = task({ currentRepoIndex: 1, githubTokenError: "\u001b]0;title\u0007token \u001b[31mrefused\u001b[0m\r" });
    const { source } = portal([flagged, waiting], ["\u001b[32mgreen\u001b[0m\r\n"]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, options);

    expect(lines).toContain("  green");
    expect(lines).toContain("12:00:00  problem · GitHub token: token refused");
    expect(lines.filter((line) => ["\u001b", "\u0007", "\r"].some((control) => line.includes(control)))).toEqual([]);
  });

  it("prints a problem whose value has a newline as a single, timestamped event line", async () => {
    const flagged = task({ currentRepoIndex: 1, githubTokenError: "token refused for core\nplease rotate the token" });
    const { source } = portal([flagged, waiting], ["a\n"]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, options);

    expect(lines).toContain("12:00:00  problem · GitHub token: token refused for core please rotate the token");
    expect(lines.some((line) => line.includes("\n"))).toBe(false);
  });

  it("rides out a network error and says when the connection is back", async () => {
    const { source } = portal([new CliError("Cannot reach https://portal.test: fetch failed"), running, waiting]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, options);

    expect(lines).toContain("12:00:00  Cannot reach https://portal.test: fetch failed; retrying");
    expect(lines).toContain("12:00:00  connection restored");
  });

  it("reports a failure on one line", async () => {
    const { source } = portal([new CliError("502 Bad Gateway:\r\n  upstream\n\u001b[1mtimed out\u001b[0m"), running, waiting]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, options);

    expect(lines).toContain("12:00:00  502 Bad Gateway: upstream timed out; retrying");
  });

  it("never stops on the snapshot it had before an outage", async () => {
    const outage = Array.from({ length: 8 }, () => new CliError("Cannot reach https://portal.test: fetch failed"));
    const { source } = portal([waiting, ...outage, running, waiting]);
    const { io, lines } = terminal();

    const result = await watchTask(running, source, io, options);

    expect(lines).toContain("12:00:00  connection restored");
    expect(lines.filter((line) => line === "12:00:00  IMPLEMENT · RUNNING · repo 2 of 2")).toHaveLength(1);
    expect(result.exitCode).toBe(0);
  });

  it("treats a failed first log read like a failed poll and attaches on the first read that works", async () => {
    const { source } = portal([running, waiting], [new CliError("502 Bad Gateway", 1, 502), "a\nb\nc\n"]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, { ...options, lines: 2 });

    expect(lines).toEqual([
      "Watching ACME-2291 · IMPLEMENT · RUNNING · repo 2 of 2 · Ctrl+C stops watching, not the task",
      "12:00:00  502 Bad Gateway; retrying",
      "12:00:00  connection restored",
      "  … 1 earlier line not shown",
      "  b",
      "  c",
      "12:00:00  IMPLEMENT · WAITING_APPROVAL",
      approvalHint,
    ]);
  });

  it("gives up after five minutes of failing polls, saying so once", async () => {
    const { source } = portal([new CliError("502 Bad Gateway", 1, 502)]);
    const { io, lines } = terminal();

    await expect(watchTask(running, source, io, options)).rejects.toThrow("502 Bad Gateway");
    expect(lines.filter((line) => line.endsWith("retrying"))).toHaveLength(1);
  });

  it("ends with a clear message when the task is deleted", async () => {
    const { source } = portal([new CliError("404 Delivery task not found", 1, 404)]);
    const { io } = terminal();

    await expect(watchTask(running, source, io, options)).rejects.toThrow("ACME-2291 is no longer in the portal.");
  });

  it("passes a lost session through", async () => {
    const { source } = portal([new AuthRequiredError("https://portal.test")]);
    const { io } = terminal();

    await expect(watchTask(running, source, io, options)).rejects.toBeInstanceOf(AuthRequiredError);
  });

  it("ends at once when the portal refuses CRUISE_TOKEN", async () => {
    const refused = new CliError("https://portal.test refused CRUISE_TOKEN (401).", 2, 401);
    const { source } = portal([refused]);
    const { io, lines } = terminal();

    await expect(watchTask(running, source, io, options)).rejects.toBe(refused);
    expect(lines.filter((line) => line.endsWith("retrying"))).toEqual([]);
  });

  it("prints nothing when quiet and still returns the final task", async () => {
    const { source } = portal([waiting]);
    const { io, lines } = terminal();

    const result = await watchTask(running, source, io, { ...options, quiet: true });

    expect(lines).toEqual([]);
    expect(result.task.phaseStatus).toBe("WAITING_APPROVAL");
  });

  it("never downloads the log when quiet", async () => {
    const { source, logReads } = portal([running, waiting], ["a\n"]);
    const { io } = terminal();

    await watchTask(running, source, io, { ...options, quiet: true });

    expect(logReads()).toBe(0);
  });

  it("never reads the log with --no-log", async () => {
    const { source, logReads } = portal([waiting], ["a\n"]);
    const { io, lines } = terminal();

    await watchTask(running, source, io, { ...options, log: false });

    expect(logReads()).toBe(0);
    expect(lines).not.toContain("  a");
  });
});
