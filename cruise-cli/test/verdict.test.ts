import { describe, expect, it } from "vitest";
import type { DeliveryTaskResponse, ExternalRunInfo } from "../src/api/types.js";
import { HANDOVER_STALE_MS } from "../src/delivery/rules.js";
import { HOLD_MS, SETTLE_MS, START_GRACE_MS, verdict } from "../src/watch/verdict.js";
import { task } from "./fixtures.js";

const at = (phase: string, phaseStatus: string, extra: Partial<DeliveryTaskResponse> = {}) => task({ phase, phaseStatus, ...extra });
/** A day after the fixture's last activity, so no hand-over is live unless a test says so. */
const now = Date.parse("2026-10-03T12:00:00Z");
/** A `lastActivityAt` this long before `now`. */
const activeAgo = (ms: number) => new Date(now - ms).toISOString();
const fresh = { heldMs: 0, expectStart: false, moved: false, now };
/** The status was reached while watching. */
const moved = { ...fresh, moved: true };
const lastRepo = { currentRepoIndex: 1 };
const externalImplement: ExternalRunInfo = {
  kind: "IMPLEMENT",
  state: "COMPLETED",
  agent: "Forge",
  requiredAgent: null,
  attempt: 1,
  mode: "INITIAL",
  source: null,
};

describe("verdict", () => {
  it("keeps watching a running phase and stops on a done task", () => {
    expect(verdict(at("IMPLEMENT", "RUNNING"), fresh)).toBeNull();
    expect(verdict(at("DONE", "COMPLETED"), fresh)).toEqual({ exitCode: 0, message: "ACME-2291 is done." });
  });

  it("ends a failed phase with exit 1 and a way forward", () => {
    expect(verdict(at("IMPLEMENT", "FAILED"), fresh)).toEqual({
      exitCode: 1,
      message:
        "IMPLEMENT of ACME-2291 failed. Continue the failed run with `cruise run ACME-2291 --retry`, or start it over with `cruise run ACME-2291`.",
    });
    expect(verdict(at("IMPLEMENT", "FAILED", { approvableDespiteFailure: true }), fresh)?.message).toContain("`cruise approve ACME-2291 --anyway`");
    expect(verdict(at("TESTING", "FAILED"), fresh)).toEqual({ exitCode: 1, message: "TESTING of ACME-2291 failed. Run the QA rework again with `cruise changes ACME-2291`." });
  });

  it("waits for a pending phase only when a start is expected", () => {
    const pending = at("IMPLEMENT", "PENDING");
    expect(verdict(pending, fresh)).toEqual({ exitCode: 0, message: "IMPLEMENT of ACME-2291 has not started. Start it with `cruise run ACME-2291`." });
    expect(verdict(pending, { ...fresh, expectStart: true, heldMs: 10_000 })).toBeNull();
    expect(verdict(pending, { ...fresh, moved: true, heldMs: 10_000 })).toBeNull();
    expect(verdict(pending, { ...fresh, expectStart: true, heldMs: START_GRACE_MS })?.exitCode).toBe(1);
    expect(verdict(at("IMPLEMENT", "PENDING", { queued: true }), fresh)).toBeNull();
  });

  it("stops on a pending QA phase at once, saying it is with QA rather than pointing at cruise run: nothing starts there by itself", () => {
    // A QA rework or a merge borrows the status for its session and gives the PENDING back; no grace is owed to it.
    const withQa = { exitCode: 0, message: "TESTING of ACME-2291 is with QA." };
    const pending = at("TESTING", "PENDING", { canActOnQa: true });
    expect(verdict(pending, fresh)).toEqual(withQa);
    expect(verdict(pending, { ...moved, heldMs: 10_000 })).toEqual(withQa);
    expect(verdict(pending, { ...fresh, expectStart: true, heldMs: 10_000 })).toEqual(withQa);
    expect(verdict(at("TESTING", "PENDING", { queued: true }), moved)).toBeNull();
  });

  it("stops on approval at once, except between repositories or under autopilot", () => {
    expect(verdict(at("IMPLEMENT", "WAITING_APPROVAL", lastRepo), fresh)).toEqual({
      exitCode: 0,
      message:
        "IMPLEMENT of ACME-2291 is waiting for your approval: `cruise approve ACME-2291 --run-next` starts the next phase, `cruise approve ACME-2291` only approves.",
    });
    expect(verdict(at("IMPLEMENT", "WAITING_APPROVAL"), { ...fresh, heldMs: 10_000 })).toBeNull();
    expect(verdict(at("IMPLEMENT", "WAITING_APPROVAL"), { ...fresh, heldMs: SETTLE_MS })?.exitCode).toBe(0);
    expect(verdict(at("PLAN", "WAITING_APPROVAL", { ...lastRepo, autopilot: true }), { ...fresh, heldMs: 10_000 })).toBeNull();
    expect(verdict(at("PLAN", "WAITING_APPROVAL", { ...lastRepo, autopilot: true }), { ...fresh, heldMs: SETTLE_MS })?.exitCode).toBe(0);
  });

  it("holds a WAITING_APPROVAL reached while watching before stopping on it", () => {
    const waiting = at("IMPLEMENT", "WAITING_APPROVAL", lastRepo);
    expect(verdict(waiting, { ...moved, heldMs: 10_000 })).toBeNull();
    expect(verdict(waiting, { ...moved, heldMs: HOLD_MS })?.exitCode).toBe(0);
  });

  it("holds a FAILED reached while watching, and stops at once on one it attached to", () => {
    const failed = at("IMPLEMENT", "FAILED");
    expect(verdict(failed, { ...moved, heldMs: 10_000 })).toBeNull();
    expect(verdict(failed, { ...moved, heldMs: HOLD_MS })?.exitCode).toBe(1);
    expect(verdict(failed, fresh)?.exitCode).toBe(1);
  });

  it("holds a FAILED seen right after the command started or continued the phase", () => {
    // The old session, killed by Retry & continue, may still write FAILED after the command re-read the task.
    const failed = at("IMPLEMENT", "FAILED");
    expect(verdict(failed, { ...fresh, expectStart: true, heldMs: 10_000 })).toBeNull();
    expect(verdict(failed, { ...fresh, expectStart: true, heldMs: HOLD_MS })?.exitCode).toBe(1);
  });

  it("lets the longer settle win between repositories reached while watching", () => {
    const between = at("IMPLEMENT", "WAITING_APPROVAL");
    expect(verdict(between, { ...moved, heldMs: HOLD_MS })).toBeNull();
    expect(verdict(between, { ...moved, heldMs: SETTLE_MS })?.exitCode).toBe(0);
  });

  it("keeps watching past the settle while the portal hands a phase over to its next repository", () => {
    const handover = at("IMPLEMENT", "WAITING_APPROVAL", { lastActivityAt: activeAgo(120_000) });
    expect(verdict(handover, { ...fresh, heldMs: 120_000 })).toBeNull();
    expect(verdict(handover, { ...moved, heldMs: 120_000 })).toBeNull();
  });

  it("stops on a hand-over the portal never finished once it is stale, with the approval hint", () => {
    const stopped = at("IMPLEMENT", "WAITING_APPROVAL", { lastActivityAt: activeAgo(HANDOVER_STALE_MS) });
    expect(verdict(stopped, { ...moved, heldMs: HANDOVER_STALE_MS })).toEqual({
      exitCode: 0,
      message:
        "IMPLEMENT of ACME-2291 is waiting for your approval: `cruise approve ACME-2291 --run-next` starts the next phase, `cruise approve ACME-2291` only approves.",
    });
  });

  it("settles between repositories as before when the last activity is unknown", () => {
    const unknown = at("IMPLEMENT", "WAITING_APPROVAL", { lastActivityAt: null });
    expect(verdict(unknown, { ...fresh, heldMs: 10_000 })).toBeNull();
    expect(verdict(unknown, { ...fresh, heldMs: SETTLE_MS })?.exitCode).toBe(0);
  });

  it("does not wait between repositories or for autopilot in a phase an external agent runs", () => {
    expect(verdict(at("IMPLEMENT", "WAITING_APPROVAL", { externalRun: externalImplement }), fresh)?.exitCode).toBe(0);
    expect(verdict(at("IMPLEMENT", "WAITING_APPROVAL", { ...lastRepo, autopilot: true, externalRun: externalImplement }), fresh)?.exitCode).toBe(0);
  });

  it("says who acts next in REVIEW and the QA phases, which are entered waiting", () => {
    expect(verdict(at("REVIEW", "WAITING_APPROVAL", lastRepo), fresh)?.message).toBe(
      "REVIEW of ACME-2291 is waiting for approval. Approve it with `cruise approve ACME-2291`.",
    );
    expect(verdict(at("REVIEW", "WAITING_APPROVAL", { ...lastRepo, autopilot: true }), fresh)?.message).toContain(
      "Autopilot moves it on once every PR is approved.",
    );
    expect(verdict(at("REVIEW", "WAITING_APPROVAL", { reviewByAgent: true }), fresh)?.exitCode).toBe(0);
    expect(verdict(at("PREPARATION", "WAITING_APPROVAL"), fresh)?.message).toBe("ACME-2291 is ready for QA. QA starts it.");
    // Was "When testing is finished": the hint now names who finishes.
    expect(verdict(at("TESTING", "WAITING_APPROVAL", { canActOnQa: true }), fresh)?.message).toBe(
      "TESTING of ACME-2291 is with QA. When QA is done: `cruise approve ACME-2291`.",
    );
    expect(verdict(at("TESTING", "WAITING_APPROVAL"), fresh)?.message).toBe("TESTING of ACME-2291 is with QA. QA approves it in the portal.");
  });

  it("leaves a REVIEW the implementing agent runs to that agent", () => {
    expect(verdict(at("REVIEW", "FAILED", { reviewByAgent: true }), fresh)).toEqual({
      exitCode: 1,
      message: "REVIEW of ACME-2291 failed. Continue it with `cruise run ACME-2291 --retry`.",
    });
    const pending = at("REVIEW", "PENDING", { reviewByAgent: true });
    expect(verdict(pending, fresh)).toEqual({ exitCode: 0, message: "REVIEW of ACME-2291 waits for the agent that implemented it." });
    expect(verdict(pending, { ...fresh, expectStart: true, heldMs: 10_000 })).toBeNull();
    expect(verdict(pending, { ...fresh, expectStart: true, heldMs: START_GRACE_MS })?.exitCode).toBe(0);
  });

  describe("a QA hand-over that failed", () => {
    const failedHandover = {
      ...lastRepo,
      jiraHandover: { state: "FAILED" as const, startedAt: "2026-10-02T11:30:00Z", finishedAt: "2026-10-02T11:31:00Z", error: "Jira refused Notes for QA" },
    };

    it("ends the watch with exit 1, saying why and how to try again, not as a phase waiting for approval", () => {
      expect(verdict(at("REVIEW", "WAITING_APPROVAL", failedHandover), fresh)).toEqual({
        exitCode: 1,
        message:
          "The QA hand-over of ACME-2291 failed: Jira refused Notes for QA — REVIEW waits for approval. Retry it with `cruise approve ACME-2291`, or fill the fields in by hand on the card.",
      });
      // A task without REVIEW hands over from IMPLEMENT.
      expect(verdict(at("IMPLEMENT", "WAITING_APPROVAL", failedHandover), fresh)?.message).toContain("— IMPLEMENT waits for approval.");
      expect(verdict(at("REVIEW", "WAITING_APPROVAL", { ...failedHandover, jiraHandover: { ...failedHandover.jiraHandover, error: null } }), fresh)?.message).toBe(
        "The QA hand-over of ACME-2291 failed — REVIEW waits for approval. Retry it with `cruise approve ACME-2291`, or fill the fields in by hand on the card.",
      );
    });

    it("is held like any status reached while watching", () => {
      const failed = at("REVIEW", "WAITING_APPROVAL", failedHandover);
      expect(verdict(failed, { ...moved, heldMs: 10_000 })).toBeNull();
      expect(verdict(failed, { ...moved, heldMs: HOLD_MS })?.exitCode).toBe(1);
    });
  });
});
