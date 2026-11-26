import { describe, expect, it } from "vitest";
import { renderTaskCard } from "../src/render/task.js";
import { task } from "./fixtures.js";

const now = Date.parse("2026-10-02T11:34:00Z");
const server = "https://portal.test";

describe("renderTaskCard", () => {
  it("renders the header, phase, pipeline markers, repos and link", () => {
    const lines = renderTaskCard(task(), server, now).split("\n");

    expect(lines).toEqual([
      "ACME-2291  Add Shopify refund reason to summary sync  [Story]",
      "Phase     IMPLEMENT · RUNNING · since 2026-10-02 11:20 UTC (14m ago) · last activity 1m ago",
      "Jira      In Progress · labels AI",
      "Owner     kate@acme.example · started by kate@acme.example · autopilot off · queued no",
      "Pipeline  RESEARCH ✓  DESIGN –  PLAN ✓  IMPLEMENT ●  REVIEW ·  PREPARATION ·  TESTING ·  TEST_RESULT ·  DONE ·",
      "Repos",
      "  core        PR OPEN · CI SUCCESS · approvals 1 (1 human) · conflicts no · unresolved threads 0",
      "              https://github.com/acme-org/core/pull/8841",
      "  web         branch created, no PR yet",
      "Open      https://portal.test/delivery/ACME-2291",
    ]);
  });

  it("lists the phases the project has: no QA phase where QA is off, unless the task has one", () => {
    const withoutQa = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW"];
    const reviewLast = task({ phases: ["RESEARCH", "PLAN", "IMPLEMENT", "REVIEW"] });

    expect(renderTaskCard(reviewLast, server, now, { phases: withoutQa })).toContain(
      "Pipeline  RESEARCH ✓  DESIGN –  PLAN ✓  IMPLEMENT ●  REVIEW ·  DONE ·\n",
    );
    // A task that has QA phases keeps them, whatever the project says now: nothing of the task is hidden.
    expect(renderTaskCard(task(), server, now, { phases: withoutQa })).toContain("REVIEW ·  PREPARATION ·  TESTING ·  TEST_RESULT ·  DONE ·");
    // A portal that does not say lists every phase, as before.
    expect(renderTaskCard(reviewLast, server, now)).toContain("REVIEW ·  PREPARATION –  TESTING –  TEST_RESULT –  DONE ·");
  });

  it("links the card under its project's address when the project is known", () => {
    expect(renderTaskCard(task(), server, now, { projectKey: "backend" })).toContain("Open      https://portal.test/p/backend/delivery/ACME-2291");
  });

  it("adds the external run and problem lines only when present", () => {
    const text = renderTaskCard(
      task({
        externalRun: { kind: "IMPLEMENT", state: "CLAIMED", agent: "implement-bot-1", requiredAgent: null, attempt: 2, mode: "INITIAL", source: null },
        githubTokenError: "token refused for core",
        reworkWarning: "sent to Rework in Jira without a comment",
      }),
      server,
      now,
    );

    expect(text).toContain("External  IMPLEMENT · CLAIMED by implement-bot-1 · attempt 2 · mode INITIAL");
    expect(text).toContain("Problems  GitHub token: token refused for core");
    expect(text).toContain("          Rework: sent to Rework in Jira without a comment");
    expect(text).not.toContain("Jira transition:");
  });

  it("says where the QA hand-over stands, and a failed one is a problem", () => {
    const running = renderTaskCard(
      task({
        phase: "REVIEW",
        phaseStatus: "RUNNING",
        jiraHandover: { state: "RUNNING", startedAt: "2026-10-02T11:30:00Z", finishedAt: null, error: null },
      }),
      server,
      now,
    );
    const failed = renderTaskCard(
      task({
        phase: "REVIEW",
        phaseStatus: "WAITING_APPROVAL",
        jiraHandover: { state: "FAILED", startedAt: "2026-10-02T11:30:00Z", finishedAt: "2026-10-02T11:32:00Z", error: "Jira did not take the fields" },
      }),
      server,
      now,
    );

    expect(running).toMatch(/Handover {2}QA fields being worked out since 2026-10-02 11:30 UTC \(.+\); the task moves to QA once they are on the Jira issue/);
    expect(failed).toContain("Problems  QA hand-over: Jira did not take the fields — approve again to retry, or fill it in by hand on the card");
    expect(failed).not.toContain("Handover  ");
  });

  it("prints unknown PR facts and a task without repos", () => {
    const text = renderTaskCard(
      task({
        repoTargets: [
          {
            repo: "core",
            branch: "feature/ACME-2291",
            branchCreated: true,
            prUrl: "https://github.com/acme-org/core/pull/1",
            approvalCount: 0,
            humanApprovalCount: 0,
            prState: null,
            prConflicts: null,
            prUnresolvedThreads: null,
            prCiState: null,
          },
        ],
      }),
      server,
      now,
    );
    expect(text).toContain("  core        PR unknown · CI unknown · approvals 0 (0 human) · conflicts unknown · unresolved threads unknown");
    expect(renderTaskCard(task({ repoTargets: [] }), server, now)).toContain("Repos\n  none\n");
  });

  it("shows DONE as the current phase of a finished task", () => {
    const text = renderTaskCard(task({ phase: "DONE", phaseStatus: "COMPLETED" }), server, now);
    expect(text).toContain("DONE ●");
    expect(text).not.toContain("DONE –");
  });

  it("widens the repo column so a long repo name doesn't run into the PR facts", () => {
    const text = renderTaskCard(
      task({
        repoTargets: [
          {
            repo: "cruise-portal-ui",
            branch: "feature/ACME-2291",
            branchCreated: true,
            prUrl: "https://github.com/acme-org/cruise-portal-ui/pull/1",
            approvalCount: 1,
            humanApprovalCount: 1,
            prState: "OPEN",
            prConflicts: false,
            prUnresolvedThreads: 0,
            prCiState: "SUCCESS",
          },
        ],
      }),
      server,
      now,
    );
    expect(text).toContain("  cruise-portal-ui  PR OPEN");
    expect(text).toContain(`${" ".repeat(20)}https://github.com/acme-org/cruise-portal-ui/pull/1`);
  });

  it("shows 'just now' when the last activity is this instant", () => {
    const text = renderTaskCard(task({ lastActivityAt: new Date(now).toISOString() }), server, now);
    expect(text).toContain("last activity just now");
  });
});

describe("renderTaskCard extras", () => {
  const inQa = task({ phase: "TESTING", phaseStatus: "WAITING_APPROVAL" });
  const lines = (text: string) => text.split("\n");

  it("shows the test server the task is deployed on, as the card's QA environment panel", () => {
    const text = renderTaskCard(inQa, server, now, {
      qa: {
        configured: true,
        availableNumbers: [2],
        taskCard: {
          number: 3,
          status: "TESTING",
          infraStatus: "HEALTHY",
          deployedRepos: { core: "feature/ACME-2291", "web": "production" },
          failedDeployments: ["web"],
          prTitle: null,
        },
      },
    });

    expect(lines(text)).toEqual(
      expect.arrayContaining([
        "QA env    test server #3 · TESTING · infra HEALTHY",
        "          core → feature/ACME-2291",
        "          web → production",
        "          failed deployments: web",
      ]),
    );
  });

  it("says where a task not deployed yet could go: the free servers, or the queue", () => {
    expect(renderTaskCard(inQa, server, now, { qa: { configured: true, availableNumbers: [2, 5], queuedCount: 0 } })).toContain(
      "QA env    not deployed on a test server yet · free: #2, #5",
    );
    expect(renderTaskCard(inQa, server, now, { qa: { configured: true, availableNumbers: [], queuedCount: 3 } })).toContain(
      "QA env    not deployed on a test server yet · no server free, 3 waiting in the queue",
    );
  });

  it("names a QA app it could not read, and shows nothing where the Test Server connection is not set up", () => {
    expect(renderTaskCard(inQa, server, now, { qa: { error: "502 [Test server] request failed" } })).toContain(
      "QA env    unavailable: 502 [Test server] request failed",
    );
    expect(renderTaskCard(inQa, server, now, { qa: { configured: false } })).not.toContain("QA env");
  });

  it("puts the place in the queue beside queued", () => {
    expect(renderTaskCard(task({ queued: true }), server, now, { queuePosition: 2 })).toContain("autopilot off · queued yes, place 2");
    expect(renderTaskCard(task({ queued: true }), server, now, { queuePosition: null })).toContain("autopilot off · queued yes\n");
  });
});
