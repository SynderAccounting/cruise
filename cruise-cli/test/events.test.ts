import { describe, expect, it } from "vitest";
import type { ExternalRunInfo, RepoTargetInfo } from "../src/api/types.js";
import { phaseLine, taskEvents } from "../src/watch/events.js";
import { task } from "./fixtures.js";

const base = task();
const withRepo = (index: number, changes: Partial<RepoTargetInfo>) =>
  task({ repoTargets: base.repoTargets.map((repo, i) => (i === index ? { ...repo, ...changes } : repo)) });
const run = (kind: string, state = "CLAIMED"): ExternalRunInfo => ({
  kind,
  state,
  agent: "Forge",
  requiredAgent: null,
  attempt: 1,
  mode: "INITIAL",
  source: null,
});
const uiPr = "https://github.com/acme-org/web/pull/7";
const preparingSince = "2026-10-02T11:34:00Z";

describe("phaseLine", () => {
  it("shows the repository position only while running more than one", () => {
    expect(phaseLine(task())).toBe("IMPLEMENT · RUNNING · repo 1 of 2");
    expect(phaseLine(task({ currentRepoIndex: 1 }))).toBe("IMPLEMENT · RUNNING · repo 2 of 2");
    expect(phaseLine(task({ phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 1 }))).toBe("IMPLEMENT · WAITING_APPROVAL");
    expect(phaseLine(task({ reworkRepos: ["core"] }))).toBe("IMPLEMENT · RUNNING");
  });

  it("says which repository finished while a local phase waits between two", () => {
    // Was "IMPLEMENT · WAITING_APPROVAL": between repositories that status is not a stop, so the line no longer says it.
    expect(phaseLine(task({ phaseStatus: "WAITING_APPROVAL" }))).toBe("IMPLEMENT · repo 1 of 2 finished");
  });

  it("shows no repository position for a phase an external agent runs", () => {
    expect(phaseLine(task({ externalRun: run("IMPLEMENT") }))).toBe("IMPLEMENT · RUNNING");
    expect(phaseLine(task({ phaseStatus: "WAITING_APPROVAL", externalRun: run("IMPLEMENT", "COMPLETED") }))).toBe("IMPLEMENT · WAITING_APPROVAL");
    expect(phaseLine(task({ externalRun: run("REVIEW") }))).toBe("IMPLEMENT · RUNNING · repo 1 of 2");
  });

  it("shows no repository position for a RUNNING agent-run REVIEW, even though its round is a REVIEW_REWORK run", () => {
    // The agent's REVIEW rounds never move currentRepoIndex, so a position here would be stuck at "repo 1 of n".
    expect(phaseLine(task({ phase: "REVIEW", reviewByAgent: true, externalRun: run("REVIEW_REWORK") }))).toBe("REVIEW · RUNNING");
  });

  it("says a start the portal is still preparing is preparing, with no repository position", () => {
    expect(phaseLine(task({ preparingSince }))).toBe("IMPLEMENT · RUNNING · preparing");
    // The next repository's start is prepared the same way.
    expect(phaseLine(task({ preparingSince, currentRepoIndex: 1 }))).toBe("IMPLEMENT · RUNNING · preparing");
  });
});

describe("taskEvents", () => {
  it("reports nothing when nothing changed", () => {
    expect(taskEvents(base, task())).toEqual([]);
  });

  it("reports a status change, a phase change and a repository switch", () => {
    const lastRepo = task({ currentRepoIndex: 1 });
    expect(taskEvents(lastRepo, task({ currentRepoIndex: 1, phaseStatus: "WAITING_APPROVAL" }))).toEqual(["IMPLEMENT · WAITING_APPROVAL"]);
    // Was "IMPLEMENT · WAITING_APPROVAL": the first of two repositories finishing now says so.
    expect(taskEvents(base, task({ phaseStatus: "WAITING_APPROVAL" }))).toEqual(["IMPLEMENT · repo 1 of 2 finished"]);
    expect(taskEvents(base, task({ phase: "REVIEW", phaseStatus: "PENDING" }))).toEqual(["REVIEW · PENDING"]);
    expect(taskEvents(base, task({ currentRepoIndex: 1 }))).toEqual(["IMPLEMENT · RUNNING · repo 2 of 2"]);
  });

  it("reports a start being prepared, and its session starting, which only clears preparingSince", () => {
    const preparing = task({ preparingSince });
    expect(taskEvents(task({ phaseStatus: "PENDING" }), preparing)).toEqual(["IMPLEMENT · RUNNING · preparing"]);
    expect(taskEvents(preparing, task())).toEqual(["IMPLEMENT · RUNNING · repo 1 of 2"]);
    // A Retry & continue of a running phase: RUNNING all along.
    expect(taskEvents(task(), preparing)).toEqual(["IMPLEMENT · RUNNING · preparing"]);
    expect(taskEvents(preparing, task({ phaseStatus: "FAILED" }))).toEqual(["IMPLEMENT · FAILED"]);
  });

  it("reports a new pull request once, with its CI state", () => {
    const after = withRepo(1, { prUrl: uiPr, prState: "OPEN", prCiState: "PENDING" });
    expect(taskEvents(base, after)).toEqual([`web · PR opened ${uiPr}`, "web · CI PENDING"]);
  });

  it("reports PR state, CI, approvals, conflicts and threads", () => {
    expect(taskEvents(base, withRepo(0, { prState: "MERGED" }))).toEqual(["core · PR MERGED"]);
    expect(taskEvents(base, withRepo(0, { prState: "CLOSED" }))).toEqual(["core · PR CLOSED"]);
    expect(taskEvents(base, withRepo(0, { prCiState: "FAILURE" }))).toEqual(["core · CI FAILURE"]);
    expect(taskEvents(base, withRepo(0, { approvalCount: 2, humanApprovalCount: 2 }))).toEqual(["core · approvals 2 (2 human)"]);
    expect(taskEvents(base, withRepo(0, { prConflicts: true }))).toEqual(["core · conflicts with the base branch"]);
    expect(taskEvents(withRepo(0, { prConflicts: true }), base)).toEqual(["core · conflicts resolved"]);
    expect(taskEvents(base, withRepo(0, { prUnresolvedThreads: 3 }))).toEqual(["core · unresolved threads 3"]);
  });

  it("stays quiet while the review monitor first fills an open PR's state and threads", () => {
    const opened = withRepo(1, { prUrl: uiPr });
    expect(taskEvents(opened, withRepo(1, { prUrl: uiPr, prState: "OPEN", prUnresolvedThreads: 0 }))).toEqual([]);
    expect(taskEvents(opened, withRepo(1, { prUrl: uiPr, prState: "MERGED" }))).toEqual(["web · PR MERGED"]);
    expect(taskEvents(opened, withRepo(1, { prUrl: uiPr, prUnresolvedThreads: 2 }))).toEqual(["web · unresolved threads 2"]);
  });

  it("reports a pull request replaced in place", () => {
    const replacement = "https://github.com/acme-org/core/pull/8900";
    expect(taskEvents(base, withRepo(0, { prUrl: replacement }))).toEqual([`core · PR replaced by ${replacement}`]);
  });

  it("reports a repository added to or removed from the task", () => {
    const added = task({ repoTargets: [...base.repoTargets, { ...base.repoTargets[0], repo: "accounting" }] });
    expect(taskEvents(base, added)).toEqual(["accounting · added to the task"]);
    expect(taskEvents(base, task({ repoTargets: [base.repoTargets[0]] }))).toEqual(["web · removed from the task"]);
  });

  it("reports the external run, the queue, autopilot, Jira and problems", () => {
    const claimed = task({
      externalRun: { kind: "IMPLEMENT", state: "CLAIMED", agent: "Forge", requiredAgent: null, attempt: 2, mode: "INITIAL", source: null },
    });
    expect(taskEvents(base, claimed)).toEqual(["external IMPLEMENT · CLAIMED by Forge · attempt 2"]);
    expect(taskEvents(base, task({ queued: true }))).toEqual(["queued, waiting for a free session slot"]);
    expect(taskEvents(task({ queued: true }), base)).toEqual(["left the queue"]);
    expect(taskEvents(base, task({ autopilot: true }))).toEqual(["autopilot on"]);
    expect(taskEvents(base, task({ jiraStatus: "In Review" }))).toEqual(["Jira · In Review"]);
    expect(taskEvents(base, task({ githubTokenError: "token refused for core" }))).toEqual(["problem · GitHub token: token refused for core"]);
  });

  it("reports a problem that was cleared", () => {
    expect(taskEvents(task({ githubTokenError: "token refused for core" }), base)).toEqual(["GitHub token problem cleared"]);
    expect(taskEvents(task({ jiraTransitionError: "no transition to In Review" }), base)).toEqual(["Jira transition problem cleared"]);
    expect(taskEvents(task({ reworkWarning: "core was not reworked" }), base)).toEqual(["Rework problem cleared"]);
  });

  it("reports a QA hand-over that failed, with its reason, and the problem cleared once another attempt starts", () => {
    const review = { phase: "REVIEW", currentRepoIndex: 1 };
    const handingOver = task({ ...review, jiraHandover: { state: "RUNNING", startedAt: "2026-10-02T11:30:00Z", finishedAt: null, error: null } });
    const failed = task({
      ...review,
      phaseStatus: "WAITING_APPROVAL",
      jiraHandover: { state: "FAILED", startedAt: "2026-10-02T11:30:00Z", finishedAt: "2026-10-02T11:31:00Z", error: "Jira refused Notes for QA" },
    });
    const noReason = task({ ...review, phaseStatus: "WAITING_APPROVAL", jiraHandover: { ...failed.jiraHandover!, error: null } });

    expect(taskEvents(handingOver, failed)).toEqual(["REVIEW · WAITING_APPROVAL", "problem · QA hand-over: Jira refused Notes for QA"]);
    expect(taskEvents(handingOver, noReason)).toEqual(["REVIEW · WAITING_APPROVAL", "problem · QA hand-over: failed"]);
    expect(taskEvents(failed, failed)).toEqual([]);
    expect(taskEvents(failed, handingOver)).toEqual(["REVIEW · RUNNING · repo 2 of 2", "QA hand-over problem cleared"]);
  });
});
