import { describe, expect, it } from "vitest";
import type { BugFix, TaskBug } from "../src/api/types.js";
import { fixPlan, fullReworkSummary } from "../src/delivery/bugfix.js";
import { renderBugs } from "../src/render/bugs.js";

const fix = (status: string, extra: Partial<BugFix> = {}): BugFix => ({
  bugKey: "ACME-2300",
  status,
  logOutput: null,
  startedAt: null,
  mergedAt: null,
  updatedAt: null,
  reworkCount: 0,
  prs: [],
  feedback: [],
  fixReport: null,
  ...extra,
});
const bug = (key: string, extra: Partial<TaskBug> = {}): TaskBug => ({
  key,
  summary: "Refund total is off by one cent",
  status: "In Testing",
  issueType: "Bug",
  assignee: "Kate Example",
  description: null,
  ...extra,
});

describe("fixPlan", () => {
  it.each([
    ["retry", "FAILED"],
    ["rework", "MERGED"],
    ["changes", "MONITORING"],
    ["changes", "MERGED"],
    ["full-rework", "MONITORING"],
    ["full-rework", "MERGED"],
  ] as const)("%s goes ahead on a %s fix, as on the Bugs tab", (action, status) => {
    expect(fixPlan("ACME-2291", "ACME-2300", fix(status), action, { feedback: "Check the total again" })).toEqual({ kind: "go", fix: fix(status) });
  });

  it.each([
    ["retry", "MONITORING", "Nothing to retry: the fix of ACME-2300 is MONITORING."],
    ["rework", "MONITORING", 'Rework is for a merged fix, and the fix of ACME-2300 is MONITORING. Request changes on its pull request with `cruise bugfix changes ACME-2291 ACME-2300 -m "…"`.'],
    ["rework", "RUNNING", "Rework is for a merged fix, and the fix of ACME-2300 is RUNNING."],
    ["changes", "FAILED", "Request changes is for a fix whose pull request is monitored or merged, and the fix of ACME-2300 is FAILED. Retry it with `cruise bugfix retry ACME-2291 ACME-2300`."],
    ["full-rework", "PR_OPEN", "Full rework is for a fix whose pull request is monitored or merged, and the fix of ACME-2300 is PR_OPEN."],
  ] as const)("%s refuses a %s fix", (action, status, message) => {
    expect(fixPlan("ACME-2291", "ACME-2300", fix(status), action, { feedback: "Check the total again" })).toEqual({ kind: "refuse", message, exitCode: 1 });
  });

  it("refuses a bug without a fix, and changes without enough to go on", () => {
    expect(fixPlan("ACME-2291", "ACME-2300", undefined, "retry", {})).toEqual({
      kind: "refuse",
      message: "ACME-2300 has no fix on ACME-2291. See `cruise bugs ACME-2291`.",
      exitCode: 1,
    });
    expect(fixPlan("ACME-2291", "ACME-2300", fix("MONITORING"), "changes", { feedback: "fix" })).toEqual({
      kind: "refuse",
      message: 'Say what must change: -m "<text>" or -F <file>, at least 5 characters.',
      exitCode: 1,
    });
  });
});

describe("fullReworkSummary", () => {
  it("says which pull requests close and which stay merged", () => {
    const subject = fix("MONITORING", {
      reworkCount: 1,
      prs: [
        { repo: "core", prUrl: "https://github.com/acme-org/core/pull/9001", merged: false, approvalCount: 0, humanApprovalCount: 0 },
        { repo: "web", prUrl: "https://github.com/acme-org/web/pull/77", merged: true, approvalCount: 2, humanApprovalCount: 1 },
      ],
    });
    expect(fullReworkSummary("ACME-2291", subject)).toEqual([
      "Full rework of the fix of ACME-2300 on ACME-2291 (now MONITORING, rework #1):",
      "  core: pull request https://github.com/acme-org/core/pull/9001 closed, its branch deleted",
      "  web: pull request https://github.com/acme-org/web/pull/77 is merged and stays",
      "  Thrown away: the current attempt. A fresh one starts on a new branch, after the fixes queued before it.",
    ]);
  });
});

describe("renderBugs", () => {
  it("lists each bug with its fix, as the Bugs tab does", () => {
    const fixes = [
      fix("MONITORING", {
        reworkCount: 1,
        prs: [{ repo: "core", prUrl: "https://github.com/acme-org/core/pull/9001", merged: false, approvalCount: 1, humanApprovalCount: 1 }],
        feedback: [{ source: "HUMAN", author: "kate", comment: "Still off", createdAt: null }],
      }),
      fix("MERGED", { bugKey: "ACME-2399" }),
    ];
    expect(renderBugs("ACME-2291", [bug("ACME-2300"), bug("ACME-2301", { summary: "Missing reason", issueType: "Acceptance Bug", status: "To Do", assignee: null })], fixes).split("\n")).toEqual([
      "ACME-2300  Refund total is off by one cent",
      "           Bug · In Testing · Kate Example",
      "           fix MONITORING · rework #1 · 1 change request",
      "           core  https://github.com/acme-org/core/pull/9001 · approvals 1 (1 human)",
      "ACME-2301  Missing reason",
      "           Acceptance Bug · To Do · nobody",
      "           no fix yet",
    ]);
  });

  it("says when the task has no acceptance bugs", () => {
    expect(renderBugs("ACME-2291", [], [])).toBe("No acceptance bugs linked to ACME-2291.");
  });

  it("lines up the pull requests of a fix in several repositories", () => {
    const twoRepos = fix("MONITORING", {
      prs: [
        { repo: "daily-summary", prUrl: "https://github.com/acme-org/daily-summary/pull/1254", merged: false, approvalCount: 1, humanApprovalCount: 0 },
        { repo: "core", prUrl: "https://github.com/acme-org/core/pull/9001", merged: true, approvalCount: 2, humanApprovalCount: 1 },
      ],
    });
    expect(renderBugs("ACME-2291", [bug("ACME-2300")], [twoRepos]).split("\n").slice(3)).toEqual([
      "           daily-summary  https://github.com/acme-org/daily-summary/pull/1254 · approvals 1 (0 human)",
      "           core           https://github.com/acme-org/core/pull/9001 · merged",
    ]);
  });

  it("marks a merged pull request", () => {
    const merged = fix("MERGED", {
      prs: [{ repo: "core", prUrl: "https://github.com/acme-org/core/pull/9001", merged: true, approvalCount: 2, humanApprovalCount: 1 }],
    });
    expect(renderBugs("ACME-2291", [bug("ACME-2300")], [merged])).toContain("          core  https://github.com/acme-org/core/pull/9001 · merged");
  });

  it("marks a pull request closed without merging, instead of its approvals", () => {
    const closed = fix("MONITORING", {
      prs: [{ repo: "core", prUrl: "https://github.com/acme-org/core/pull/9001", merged: false, closed: true, approvalCount: 1, humanApprovalCount: 1 }],
    });
    expect(renderBugs("ACME-2291", [bug("ACME-2300")], [closed])).toContain("          core  https://github.com/acme-org/core/pull/9001 · closed");
  });
});
