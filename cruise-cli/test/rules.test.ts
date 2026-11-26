import { describe, expect, it } from "vitest";
import type { DeliveryTaskResponse, ExternalRunInfo, RepoTargetInfo } from "../src/api/types.js";
import {
  HANDOVER_STALE_MS,
  approvePlan,
  betweenRepos,
  changesPlan,
  defaultReworkFrom,
  externalPhase,
  handingOver,
  isQaPhase,
  mergePlan,
  preparing,
  qaStanding,
  qaStarted,
  restartablePhases,
  reworkPlan,
  reworkScope,
  runNextAllowed,
  scopeSize,
  startPlan,
  startQaPlan,
  stopPlan,
  stoppedHint,
} from "../src/delivery/rules.js";
import { task } from "./fixtures.js";

const at = (phase: string, phaseStatus: string, extra: Partial<DeliveryTaskResponse> = {}) => task({ phase, phaseStatus, ...extra });
const qaBegun = [{ phase: "PREPARATION", startedAt: "2026-10-03T09:00:00Z", completedAt: null }];
/** When the rules are asked: a day after the fixture's last activity, so no hand-over is live unless a test says so. */
const now = Date.parse("2026-10-03T12:00:00Z");
/** A `lastActivityAt` this long before `now`. */
const activeAgo = (ms: number) => new Date(now - ms).toISOString();
const run = (kind: string, state = "CLAIMED"): ExternalRunInfo => ({
  kind,
  state,
  agent: "Forge",
  requiredAgent: null,
  attempt: 1,
  mode: "INITIAL",
  source: null,
});

describe("helpers", () => {
  it("knows the QA phases and where Approve & Run Next exists", () => {
    expect(["PREPARATION", "TESTING", "TEST_RESULT"].every(isQaPhase)).toBe(true);
    expect(isQaPhase("REVIEW")).toBe(false);
    expect(["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT"].every(runNextAllowed)).toBe(true);
    expect(runNextAllowed("REVIEW")).toBe(false);
  });

  it("QA has started once PREPARATION has a start time", () => {
    expect(qaStarted(at("PREPARATION", "WAITING_APPROVAL"))).toBe(false);
    expect(qaStarted(at("PREPARATION", "WAITING_APPROVAL", { phaseTimings: qaBegun }))).toBe(true);
  });

  it("says where a QA phase waiting for people stands and who moves it on", () => {
    expect(qaStanding(at("PREPARATION", "WAITING_APPROVAL", { canActOnQa: true }))).toBe("ACME-2291 is ready for QA. Start it with `cruise start-qa ACME-2291`.");
    expect(qaStanding(at("PREPARATION", "WAITING_APPROVAL"))).toBe("ACME-2291 is ready for QA. QA starts it.");
    expect(qaStanding(at("PREPARATION", "WAITING_APPROVAL", { phaseTimings: qaBegun }))).toBe(
      "PREPARATION of ACME-2291 is with QA. QA approves it in the portal.",
    );
    expect(qaStanding(at("TESTING", "WAITING_APPROVAL"))).toBe("TESTING of ACME-2291 is with QA. QA approves it in the portal.");
    expect(qaStanding(at("TEST_RESULT", "WAITING_APPROVAL", { canActOnQa: true }))).toBe(
      "TEST_RESULT of ACME-2291 is with QA. When QA is done: `cruise approve ACME-2291`.",
    );
  });

  it("a start is being prepared while the task is RUNNING with preparingSince", () => {
    const preparingSince = "2026-10-03T11:59:00Z";
    expect(preparing(task({ preparingSince }))).toBe(true);
    expect(preparing(task())).toBe(false);
    expect(preparing(task({ preparingSince: undefined }))).toBe(false);
    expect(preparing(at("IMPLEMENT", "FAILED", { preparingSince }))).toBe(false);
  });

  it("counts the rework scope when there is one", () => {
    expect(scopeSize(task())).toBe(2);
    expect(scopeSize(task({ reworkRepos: ["web"] }))).toBe(1);
  });
});

describe("externalPhase and betweenRepos", () => {
  it("takes a phase as external when the external run is of that phase", () => {
    expect(externalPhase(task())).toBe(false);
    expect(externalPhase(task({ externalRun: run("IMPLEMENT") }))).toBe(true);
    expect(externalPhase(task({ externalRun: run("REVIEW") }))).toBe(false);
  });

  it("also takes an agent-run REVIEW as external, even when its run's kind is a rework round", () => {
    expect(externalPhase(task({ phase: "REVIEW", reviewByAgent: true, externalRun: run("REVIEW_REWORK") }))).toBe(true);
    // Without reviewByAgent, REVIEW_REWORK is just an unrelated kind, like any other phase's foreign external run.
    expect(externalPhase(task({ phase: "REVIEW", reviewByAgent: false, externalRun: run("REVIEW_REWORK") }))).toBe(false);
  });

  it("is between repositories only while a local per-repository phase waits before its last one", () => {
    const waitingAt = (extra: Parameters<typeof task>[0] = {}) => task({ phaseStatus: "WAITING_APPROVAL", ...extra });
    expect(betweenRepos(waitingAt())).toBe(true);
    expect(betweenRepos(waitingAt({ phase: "REVIEW" }))).toBe(true);
    expect(betweenRepos(waitingAt({ currentRepoIndex: 1 }))).toBe(false);
    expect(betweenRepos(waitingAt({ reworkRepos: ["core"] }))).toBe(false);
    expect(betweenRepos(waitingAt({ externalRun: run("IMPLEMENT", "COMPLETED") }))).toBe(false);
    expect(betweenRepos(waitingAt({ phase: "TESTING" }))).toBe(false);
    expect(betweenRepos(waitingAt({ phase: "REVIEW", reviewByAgent: true }))).toBe(false);
    expect(betweenRepos(task())).toBe(false);
    expect(betweenRepos(task({ phaseStatus: "FAILED" }))).toBe(false);
  });
});

describe("handingOver", () => {
  const between = (lastActivityAt: string | null, extra: Partial<DeliveryTaskResponse> = {}) =>
    at("IMPLEMENT", "WAITING_APPROVAL", { lastActivityAt, ...extra });

  it("hands over between two repositories for five minutes after the session that ended", () => {
    expect(handingOver(between(activeAgo(10_000)), now)).toBe(true);
    expect(handingOver(between(activeAgo(HANDOVER_STALE_MS - 1)), now)).toBe(true);
    expect(handingOver(between(activeAgo(HANDOVER_STALE_MS)), now)).toBe(false);
    expect(handingOver(between(activeAgo(600_000)), now)).toBe(false);
  });

  it("does not hand over when the last activity is unknown", () => {
    expect(handingOver(between(null), now)).toBe(false);
    expect(handingOver(between("not a time"), now)).toBe(false);
  });

  it("hands over only between two repositories", () => {
    expect(handingOver(between(activeAgo(10_000), { currentRepoIndex: 1 }), now)).toBe(false);
    expect(handingOver(at("IMPLEMENT", "RUNNING", { lastActivityAt: activeAgo(10_000) }), now)).toBe(false);
    expect(handingOver(at("IMPLEMENT", "FAILED", { lastActivityAt: activeAgo(10_000) }), now)).toBe(false);
  });
});

describe("startPlan", () => {
  const cases: Array<[string, boolean, string]> = [
    ["PENDING", false, "start"],
    ["FAILED", false, "start"],
    ["RUNNING", false, "attach"],
    ["RUNNING", true, "continue"],
    ["FAILED", true, "continue"],
  ];
  it.each(cases)("%s with retry=%s is %s", (status, retry, kind) => {
    expect(startPlan(at("IMPLEMENT", status), { retry, now })).toEqual({ kind });
  });

  it("has nothing to retry on a pending phase", () => {
    expect(startPlan(at("IMPLEMENT", "PENDING"), { retry: true, now })).toEqual({
      kind: "refuse",
      message: "Nothing to retry: IMPLEMENT of ACME-2291 is PENDING.",
      exitCode: 1,
    });
  });

  it("a done task has nothing to run, which is not an error", () => {
    expect(startPlan(at("DONE", "COMPLETED"), { retry: false, now })).toEqual({
      kind: "refuse",
      message: "ACME-2291 is done; there is nothing to run.",
      exitCode: 0,
    });
  });

  const qaCases: Array<[string, string, string, Partial<DeliveryTaskResponse>, string]> = [
    ["a session runs", "TESTING", "RUNNING", {}, "A session is running on TESTING of ACME-2291; watch it with `cruise watch ACME-2291`."],
    ["QA has not started", "PREPARATION", "WAITING_APPROVAL", {}, "ACME-2291 is ready for QA. QA starts it."],
    [
      "QA started, without the QA role",
      "PREPARATION",
      "WAITING_APPROVAL",
      { phaseTimings: qaBegun },
      "PREPARATION of ACME-2291 is with QA. QA approves it in the portal.",
    ],
    ["QA tests, without the QA role", "TESTING", "WAITING_APPROVAL", {}, "TESTING of ACME-2291 is with QA. QA approves it in the portal."],
    [
      "QA tests, with the QA role",
      "TEST_RESULT",
      "WAITING_APPROVAL",
      { canActOnQa: true },
      "TEST_RESULT of ACME-2291 is with QA. When QA is done: `cruise approve ACME-2291`.",
    ],
    ["the phase is pending", "TESTING", "PENDING", { canActOnQa: true }, "TESTING of ACME-2291 is with QA."],
  ];
  it.each(qaCases)("a QA phase where %s says who moves it on, with or without --retry", (_, phase, status, extra, message) => {
    for (const retry of [false, true]) {
      expect(startPlan(at(phase, status, extra), { retry, now })).toEqual({ kind: "refuse", message, exitCode: 1 });
    }
  });

  it("a failed QA phase points at the QA rework, with or without --retry", () => {
    const message = "TESTING of ACME-2291 failed. Run the QA rework again with `cruise changes ACME-2291`.";
    expect(startPlan(at("TESTING", "FAILED"), { retry: false, now })).toMatchObject({ kind: "refuse", exitCode: 1, message });
    expect(startPlan(at("TESTING", "FAILED"), { retry: true, now })).toMatchObject({ kind: "refuse", exitCode: 1, message });
  });

  it("a REVIEW the implementing agent runs has nothing to start while pending or failed", () => {
    const message = "REVIEW of ACME-2291 is run by the agent that implemented it; there is nothing to start.";
    expect(startPlan(at("REVIEW", "PENDING", { reviewByAgent: true }), { retry: false, now })).toMatchObject({ kind: "refuse", message });
    expect(startPlan(at("REVIEW", "FAILED", { reviewByAgent: true }), { retry: false, now })).toMatchObject({ kind: "refuse", message });
    expect(startPlan(at("REVIEW", "PENDING"), { retry: false, now })).toEqual({ kind: "start" });
  });

  it("an agent-run REVIEW waiting for approval gets the approval hint instead", () => {
    expect(startPlan(at("REVIEW", "WAITING_APPROVAL", { reviewByAgent: true }), { retry: false, now })).toMatchObject({
      kind: "refuse",
      message: "REVIEW of ACME-2291 is waiting for approval. Approve it with `cruise approve ACME-2291`.",
    });
  });

  it("a phase waiting for approval points at cruise approve", () => {
    expect(startPlan(at("IMPLEMENT", "WAITING_APPROVAL"), { retry: false, now })).toMatchObject({
      message: "IMPLEMENT of ACME-2291 is waiting for approval. Approve it with `cruise approve ACME-2291 --run-next`.",
    });
    expect(startPlan(at("REVIEW", "WAITING_APPROVAL"), { retry: false, now })).toMatchObject({
      message: "REVIEW of ACME-2291 is waiting for approval. Approve it with `cruise approve ACME-2291`.",
    });
  });

  it("attaches to a phase the portal is handing over to its next repository, which cruise approve would refuse", () => {
    const handover = at("IMPLEMENT", "WAITING_APPROVAL", { lastActivityAt: activeAgo(30_000) });
    expect(startPlan(handover, { retry: false, now })).toEqual({ kind: "attach" });
    expect(startPlan(handover, { retry: true, now })).toEqual({
      kind: "refuse",
      message: "Nothing to retry: IMPLEMENT of ACME-2291 is WAITING_APPROVAL.",
      exitCode: 1,
    });
  });

  it("points a hand-over the portal never finished at cruise approve", () => {
    const stopped = at("IMPLEMENT", "WAITING_APPROVAL", { lastActivityAt: activeAgo(600_000) });
    expect(startPlan(stopped, { retry: false, now })).toEqual({
      kind: "refuse",
      message: "IMPLEMENT of ACME-2291 is waiting for approval. Approve it with `cruise approve ACME-2291 --run-next`.",
      exitCode: 1,
    });
  });
});

describe("approvePlan", () => {
  const flags = { runNext: false, anyway: false };

  it("approves an agent phase and starts the next one only with --run-next", () => {
    expect(approvePlan(at("IMPLEMENT", "WAITING_APPROVAL"), flags)).toEqual({ kind: "advance", autoStart: false });
    expect(approvePlan(at("PLAN", "WAITING_APPROVAL"), { ...flags, runNext: true })).toEqual({ kind: "advance", autoStart: true });
  });

  it("approves REVIEW without starting anything", () => {
    expect(approvePlan(at("REVIEW", "WAITING_APPROVAL"), flags)).toEqual({ kind: "advance", autoStart: false });
    expect(approvePlan(at("REVIEW", "WAITING_APPROVAL"), { ...flags, runNext: true })).toEqual({
      kind: "refuse",
      message: "--run-next is only available in RESEARCH, DESIGN, PLAN and IMPLEMENT.",
      exitCode: 1,
    });
  });

  it("QA phases need the QA role and, in PREPARATION, a started QA", () => {
    expect(approvePlan(at("TESTING", "WAITING_APPROVAL"), flags)).toMatchObject({ kind: "refuse" });
    expect(approvePlan(at("TESTING", "WAITING_APPROVAL", { canActOnQa: true }), flags)).toEqual({ kind: "advance", autoStart: false });
    expect(approvePlan(at("PREPARATION", "WAITING_APPROVAL", { canActOnQa: true }), flags)).toEqual({
      kind: "refuse",
      message: "QA has not started on ACME-2291. Start it with `cruise start-qa ACME-2291` first.",
      exitCode: 1,
    });
    expect(approvePlan(at("PREPARATION", "WAITING_APPROVAL", { canActOnQa: true, phaseTimings: qaBegun }), flags)).toEqual({
      kind: "advance",
      autoStart: false,
    });
  });

  it("PREPARATION before QA starts refuses before the QA-role check", () => {
    expect(approvePlan(at("PREPARATION", "WAITING_APPROVAL"), flags)).toEqual({
      kind: "refuse",
      message: "QA has not started on ACME-2291; QA starts it.",
      exitCode: 1,
    });
  });

  it("approves a failed phase only when its work is in place and --anyway is given", () => {
    expect(approvePlan(at("IMPLEMENT", "FAILED"), flags)).toMatchObject({
      message: "IMPLEMENT of ACME-2291 failed; there is nothing to approve. Retry it with `cruise run ACME-2291 --retry`.",
    });
    const approvable = at("IMPLEMENT", "FAILED", { approvableDespiteFailure: true });
    expect(approvePlan(approvable, flags)).toMatchObject({
      message:
        "IMPLEMENT of ACME-2291 failed, but every repository has a PR or its implement.md. Approve it anyway with `cruise approve ACME-2291 --anyway`.",
    });
    expect(approvePlan(approvable, { runNext: true, anyway: true })).toEqual({ kind: "advance", autoStart: true });
  });

  it("the approve-anyway hint keeps --run-next when it was asked for", () => {
    expect(approvePlan(at("IMPLEMENT", "FAILED", { approvableDespiteFailure: true }), { runNext: true, anyway: false })).toMatchObject({
      message:
        "IMPLEMENT of ACME-2291 failed, but every repository has a PR or its implement.md. Approve it anyway with `cruise approve ACME-2291 --anyway --run-next`.",
    });
  });

  it("has nothing to approve while a phase runs or waits to start, or once the task is done", () => {
    expect(approvePlan(at("IMPLEMENT", "RUNNING"), flags)).toMatchObject({
      message: "Nothing to approve: IMPLEMENT of ACME-2291 is RUNNING. Watch it with `cruise watch ACME-2291`.",
    });
    expect(approvePlan(at("IMPLEMENT", "PENDING"), flags)).toMatchObject({
      message: "Nothing to approve: IMPLEMENT of ACME-2291 is PENDING. Start it with `cruise run ACME-2291`.",
    });
    expect(approvePlan(at("DONE", "COMPLETED"), flags)).toMatchObject({ message: "ACME-2291 is done; there is nothing to approve." });
  });

  it("a pending phase nobody starts with cruise run gets no cruise run hint", () => {
    expect(approvePlan(at("REVIEW", "PENDING", { reviewByAgent: true }), flags)).toEqual({
      kind: "refuse",
      message: "Nothing to approve: REVIEW of ACME-2291 is PENDING. It waits for the agent that implemented it.",
      exitCode: 1,
    });
    expect(approvePlan(at("REVIEW", "PENDING"), flags)).toMatchObject({
      message: "Nothing to approve: REVIEW of ACME-2291 is PENDING. Start it with `cruise run ACME-2291`.",
    });
    expect(approvePlan(at("TESTING", "PENDING", { canActOnQa: true }), flags)).toMatchObject({
      message: "Nothing to approve: TESTING of ACME-2291 is PENDING.",
    });
  });
});

describe("approvePlan on a failed QA phase", () => {
  it("points at cruise changes", () => {
    expect(approvePlan(at("TESTING", "FAILED"), { runNext: false, anyway: false })).toEqual({
      kind: "refuse",
      message: "TESTING of ACME-2291 failed; there is nothing to approve. Run the QA rework again with `cruise changes ACME-2291`.",
      exitCode: 1,
    });
  });
});

describe("stopPlan", () => {
  it("stops whatever runs, as the card's Stop does", () => {
    expect(stopPlan(at("IMPLEMENT", "RUNNING"), { now })).toEqual({ kind: "stop" });
    expect(stopPlan(at("IMPLEMENT", "RUNNING", { preparingSince: "2026-10-03T11:59:00Z" }), { now })).toEqual({ kind: "stop" });
    expect(stopPlan(at("TESTING", "RUNNING"), { now })).toEqual({ kind: "stop" });
    expect(stopPlan(at("REVIEW", "RUNNING", { reviewByAgent: true, externalRun: run("REVIEW_REWORK") }), { now })).toEqual({ kind: "stop" });
  });

  it("has nothing to stop on a done task or a phase that does not run", () => {
    expect(stopPlan(at("DONE", "COMPLETED"), { now })).toEqual({ kind: "refuse", message: "ACME-2291 is done; there is nothing to stop.", exitCode: 0 });
    for (const status of ["PENDING", "WAITING_APPROVAL", "FAILED"]) {
      expect(stopPlan(at("PLAN", status), { now })).toEqual({ kind: "refuse", message: `Nothing to stop: PLAN of ACME-2291 is ${status}.`, exitCode: 0 });
    }
  });

  it("refuses while the portal hands the phase over to its next repository: the card shows no Stop there", () => {
    const handing = at("IMPLEMENT", "WAITING_APPROVAL", { currentRepoIndex: 0, lastActivityAt: activeAgo(10_000) });
    expect(stopPlan(handing, { now })).toEqual({
      kind: "refuse",
      message: "IMPLEMENT of ACME-2291 is moving on to its next repository; stop it once the next session has started (`cruise watch ACME-2291`).",
      exitCode: 1,
    });
  });

  it("says what comes after a stop", () => {
    expect(stoppedHint(at("IMPLEMENT", "FAILED"))).toBe(
      "Continue it with `cruise run ACME-2291 --retry`, or start it over with `cruise run ACME-2291`.",
    );
    expect(stoppedHint(at("REVIEW", "FAILED", { reviewByAgent: true }))).toBe("Continue it with `cruise run ACME-2291 --retry`.");
    expect(stoppedHint(at("TESTING", "FAILED"))).toBe("Run the QA rework again with `cruise changes ACME-2291`.");
  });
});

describe("changesPlan", () => {
  const feedback = "Handle the empty list";
  /** `null` is no feedback at all: an `undefined` argument would take the default. */
  const plan = (t: DeliveryTaskResponse, text: string | null = feedback) => changesPlan(t, { now, feedback: text ?? undefined });
  const refusal = (message: string) => ({ kind: "refuse", message, exitCode: 1 });

  it("runs a phase that finished or failed again with the feedback", () => {
    expect(plan(at("PLAN", "WAITING_APPROVAL", { currentRepoIndex: 1 }))).toEqual({ kind: "changes" });
    expect(plan(at("IMPLEMENT", "FAILED"))).toEqual({ kind: "changes" });
    expect(plan(at("REVIEW", "WAITING_APPROVAL", { reviewByAgent: true }))).toEqual({ kind: "changes" });
  });

  it("applies changes to the pull requests in a QA phase, whatever its status, with or without feedback", () => {
    for (const status of ["PENDING", "RUNNING", "WAITING_APPROVAL", "FAILED"]) {
      expect(plan(at("TESTING", status), null)).toEqual({ kind: "qa" });
    }
  });

  it("refuses where the card's Changes by review is not offered", () => {
    expect(plan(at("DONE", "COMPLETED"))).toEqual(refusal("ACME-2291 is done; there is nothing to change. Start it over with `cruise rework ACME-2291`."));
    expect(plan(at("TESTING", "WAITING_APPROVAL", { repoTargets: [] }))).toEqual(refusal("ACME-2291 has no repositories; there is nothing to change."));
    expect(plan(at("IMPLEMENT", "RUNNING"))).toEqual(
      refusal(
        "A session is running on IMPLEMENT of ACME-2291; request changes once it has finished (`cruise watch ACME-2291`), or stop it first (`cruise stop ACME-2291`).",
      ),
    );
    expect(plan(at("REVIEW", "PENDING", { reviewByAgent: true }))).toEqual(
      refusal("REVIEW of ACME-2291 waits for the agent that implemented it; there is nothing to change yet."),
    );
    expect(plan(at("PLAN", "PENDING"))).toEqual(
      refusal("PLAN of ACME-2291 has not run yet; there is nothing to change. Start it with `cruise run ACME-2291`."),
    );
    expect(plan(at("PLAN", "COMPLETED"))).toEqual(refusal("Nothing to change: PLAN of ACME-2291 is COMPLETED."));
  });

  it("refuses while the portal hands the phase over to its next repository", () => {
    const handing = at("IMPLEMENT", "WAITING_APPROVAL", { currentRepoIndex: 0, lastActivityAt: activeAgo(10_000) });
    expect(plan(handing)).toEqual(
      refusal("IMPLEMENT of ACME-2291 is between repositories; request changes once the whole phase has finished (`cruise watch ACME-2291`)."),
    );
  });

  it("needs at least 5 characters of feedback, as the card does", () => {
    const message = 'Say what must change: -m "<text>" or -F <file>, at least 5 characters.';
    expect(plan(at("PLAN", "FAILED"), null)).toEqual(refusal(message));
    expect(plan(at("PLAN", "FAILED"), "fix")).toEqual(refusal(message));
    expect(plan(at("PLAN", "FAILED"), "fixit")).toEqual({ kind: "changes" });
  });
});

describe("reworkPlan", () => {
  it("knows the phases a task can start over from, and preselects like the card", () => {
    expect(restartablePhases(task())).toEqual(["RESEARCH", "PLAN", "IMPLEMENT"]);
    expect(defaultReworkFrom(task())).toBe("IMPLEMENT");
    expect(defaultReworkFrom(task({ phases: ["RESEARCH", "PLAN"] }))).toBe("PLAN");
    expect(defaultReworkFrom(task({ phases: ["REVIEW"] }))).toBeUndefined();
  });

  it("starts over from the default phase, or --from in any case, in any phase and status", () => {
    expect(reworkPlan(at("REVIEW", "WAITING_APPROVAL"), {})).toEqual({ kind: "rework", from: "IMPLEMENT" });
    expect(reworkPlan(at("DONE", "COMPLETED"), { from: "plan" })).toEqual({ kind: "rework", from: "PLAN" });
    expect(reworkPlan(at("IMPLEMENT", "RUNNING"), { from: " RESEARCH " })).toEqual({ kind: "rework", from: "RESEARCH" });
  });

  it("never starts a task over from a phase it has not reached: that would skip the current one and its approval", () => {
    expect(restartablePhases(at("PLAN", "WAITING_APPROVAL"))).toEqual(["RESEARCH", "PLAN"]);
    expect(reworkPlan(at("PLAN", "WAITING_APPROVAL"), {})).toEqual({ kind: "rework", from: "PLAN" });
    expect(reworkPlan(at("PLAN", "WAITING_APPROVAL"), { from: "implement" })).toEqual({
      kind: "refuse",
      message: "ACME-2291 can be started over from: RESEARCH, PLAN.",
      exitCode: 1,
    });
  });

  it("refuses a phase the task cannot start over from", () => {
    const refusal = { kind: "refuse", message: "ACME-2291 can be started over from: RESEARCH, PLAN, IMPLEMENT.", exitCode: 1 };
    expect(reworkPlan(at("REVIEW", "WAITING_APPROVAL"), { from: "DESIGN" })).toEqual(refusal);
    expect(reworkPlan(at("REVIEW", "WAITING_APPROVAL"), { from: "REVIEW" })).toEqual(refusal);
  });

  it("refuses a task without repositories, or without a phase to start over from", () => {
    expect(reworkPlan(at("PLAN", "FAILED", { repoTargets: [] }), {})).toEqual({
      kind: "refuse",
      message: "ACME-2291 has no repositories; there is nothing to rework.",
      exitCode: 1,
    });
    expect(reworkPlan(at("REVIEW", "FAILED", { phases: ["REVIEW", "PREPARATION"] }), {})).toEqual({
      kind: "refuse",
      message: "ACME-2291 has no phase to start over from.",
      exitCode: 1,
    });
  });
});

describe("reworkScope", () => {
  it("is every repository when none or all are named", () => {
    expect(reworkScope(task(), [])).toEqual({ kind: "scope", repos: undefined });
    expect(reworkScope(task(), ["web", "core"])).toEqual({ kind: "scope", repos: undefined });
  });

  it("names a part of them in the task's order", () => {
    expect(reworkScope(task(), ["web", "web"])).toEqual({ kind: "scope", repos: ["web"] });
  });

  it("sends no scope for a task with one repository", () => {
    expect(reworkScope(task({ repoTargets: [task().repoTargets[0]] }), ["core"])).toEqual({ kind: "scope", repos: undefined });
  });

  it("refuses a repository the task does not have", () => {
    expect(reworkScope(task(), ["core", "api"])).toEqual({
      kind: "refuse",
      message: "ACME-2291 has no repository api. Its repositories: core, web.",
      exitCode: 1,
    });
  });
});

describe("startQaPlan", () => {
  const ready = (extra: Partial<DeliveryTaskResponse> = {}) => at("PREPARATION", "WAITING_APPROVAL", { canActOnQa: true, ...extra });

  it("starts QA in PREPARATION before it has started, for those who may act on QA", () => {
    expect(startQaPlan(ready())).toEqual({ kind: "start" });
  });

  it.each<[string, DeliveryTaskResponse, string, number]>([
    ["a done task", at("DONE", "COMPLETED", { canActOnQa: true }), "ACME-2291 is done; there is no QA to start.", 0],
    ["QA started", ready({ phaseTimings: qaBegun }), "QA started on ACME-2291 at 2026-10-03 09:00 UTC; there is nothing to start.", 0],
    ["QA under way", at("TESTING", "WAITING_APPROVAL", { canActOnQa: true }), "ACME-2291 is in TESTING; QA is under way.", 0],
    [
      "a task without QA phases",
      at("REVIEW", "WAITING_APPROVAL", { canActOnQa: true, phases: ["PLAN", "IMPLEMENT", "REVIEW"] }),
      "ACME-2291 has no QA phases.",
      1,
    ],
    ["a phase before QA", at("REVIEW", "WAITING_APPROVAL", { canActOnQa: true }), "ACME-2291 is in REVIEW; Start QA comes with PREPARATION.", 1],
    [
      "a session running",
      ready({ phaseStatus: "RUNNING" }),
      "A session is running on PREPARATION of ACME-2291; start QA once it has finished (`cruise watch ACME-2291`).",
      1,
    ],
    ["no repositories", ready({ repoTargets: [] }), "ACME-2291 has no repositories; there is nothing to test.", 1],
    [
      "no right to act on QA",
      ready({ canActOnQa: false }),
      "Starting QA is for the QA role. Ask QA, or add the dev-testing label to the Jira issue of ACME-2291.",
      1,
    ],
  ])("refuses %s", (_, subject, message, exitCode) => {
    expect(startQaPlan(subject)).toEqual({ kind: "refuse", message, exitCode });
  });
});

describe("mergePlan", () => {
  const pr = (repo: string, number: number, extra: Partial<RepoTargetInfo> = {}): RepoTargetInfo => ({
    repo,
    branch: "feature/ACME-2291",
    branchCreated: true,
    prUrl: `https://github.com/acme-org/${repo}/pull/${number}`,
    approvalCount: 0,
    humanApprovalCount: 0,
    prState: "OPEN",
    prConflicts: false,
    prUnresolvedThreads: 0,
    prCiState: "SUCCESS",
    ...extra,
  });
  const waiting = (...repoTargets: RepoTargetInfo[]) => at("REVIEW", "WAITING_APPROVAL", { repoTargets });

  it("takes the one repository whose pull request has conflicts", () => {
    const conflicting = pr("web", 12, { prConflicts: true });
    expect(mergePlan(waiting(pr("core", 8841), conflicting), {})).toEqual({ kind: "merge", target: conflicting });
  });

  it("takes the repository named, when its pull request has conflicts", () => {
    const conflicting = pr("core", 8841, { prConflicts: true });
    expect(mergePlan(waiting(conflicting, pr("web", 12, { prConflicts: true })), { repo: "core" })).toEqual({ kind: "merge", target: conflicting });
  });

  it.each<[string, DeliveryTaskResponse, string | undefined, string, number]>([
    ["a done task", at("DONE", "COMPLETED", { repoTargets: [pr("core", 1, { prConflicts: true })] }), undefined, "ACME-2291 is done; there is nothing to merge any more.", 0],
    ["no conflicts anywhere", waiting(pr("core", 8841), pr("web", 12, { prConflicts: null })), undefined, "PR Info shows no merge conflicts on ACME-2291.", 0],
    [
      "conflicts in two repositories and none named",
      waiting(pr("core", 8841, { prConflicts: true }), pr("web", 12, { prConflicts: true })),
      undefined,
      "core and web have merge conflicts; choose one with --repo.",
      1,
    ],
    ["a repository the task does not have", waiting(pr("core", 8841)), "api", "ACME-2291 has no repository api. Its repositories: core.", 1],
    ["a repository without a pull request", waiting(pr("core", 8841, { prUrl: null })), "core", "core has no pull request to merge into.", 1],
    ["a merged pull request", waiting(pr("core", 8841, { prState: "MERGED", prConflicts: true })), "core", "core PR #8841 is MERGED; there is nothing to merge into.", 1],
    ["a pull request without conflicts", waiting(pr("core", 8841)), "core", "PR Info shows no merge conflicts in core PR #8841.", 0],
    ["conflicts not known yet", waiting(pr("core", 8841, { prConflicts: null })), "core", "PR Info does not know yet whether core PR #8841 has merge conflicts.", 0],
    [
      "a session running",
      at("REVIEW", "RUNNING", { repoTargets: [pr("core", 8841, { prConflicts: true })] }),
      undefined,
      "Something is running on ACME-2291; merge once it has finished (`cruise watch ACME-2291`).",
      1,
    ],
  ])("refuses %s", (_, subject, repo, message, exitCode) => {
    expect(mergePlan(subject, { repo })).toEqual({ kind: "refuse", message, exitCode });
  });
});
