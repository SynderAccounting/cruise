import { describe, expect, it } from "vitest";
import { reworkSummary } from "../src/delivery/rework.js";
import { task } from "./fixtures.js";

describe("reworkSummary", () => {
  it("lists what goes per repository, what is kept and what is thrown away", () => {
    expect(reworkSummary(task({ phase: "REVIEW", phaseStatus: "WAITING_APPROVAL" }), "IMPLEMENT", undefined)).toEqual([
      "Full rework of ACME-2291 from IMPLEMENT (now REVIEW · WAITING_APPROVAL):",
      "  core: pull request https://github.com/acme-org/core/pull/8841 closed, branch feature/ACME-2291 deleted",
      "  web: branch feature/ACME-2291 deleted",
      "  Kept: the documents of RESEARCH, PLAN",
      "  Thrown away: the documents of IMPLEMENT and every later phase, and the task's log",
    ]);
  });

  it("names the repositories outside the scope, a branch that may not be pushed, the running session and an agent's attempt", () => {
    const [core, ui] = task().repoTargets;
    const running = task({
      phase: "PLAN",
      phaseStatus: "RUNNING",
      externalRun: { kind: "PLAN", state: "CLAIMED", agent: "Forge", requiredAgent: null, attempt: 1, mode: "INITIAL", source: null },
      repoTargets: [core, { ...ui, branchCreated: false }],
    });
    expect(reworkSummary(running, "RESEARCH", ["web"])).toEqual([
      "Full rework of ACME-2291 from RESEARCH (now PLAN · RUNNING):",
      "  web: branch feature/ACME-2291 deleted if it was pushed",
      "  Outside the scope, untouched: core",
      "  Thrown away: the documents of RESEARCH and every later phase, and the task's log",
      "  The session running now is stopped first.",
      "  An attempt an external agent owns keeps its pull request and branch; the agent starts over on them.",
    ]);
  });
});
