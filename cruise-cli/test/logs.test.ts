import { describe, expect, it } from "vitest";
import type { ArchivedLogSummary } from "../src/api/types.js";
import { latestOfPhase, numberArchive, pickArchived } from "../src/delivery/logs.js";
import { describeArchived, renderArchive, sizeLabel } from "../src/render/logs.js";

const summary = (epoch: number, phase: string, reason: string, length: number, archivedAt: string): ArchivedLogSummary => ({
  id: `00000000-0000-0000-0000-00000000000${epoch}`,
  phase,
  epoch,
  reason,
  length,
  archivedAt,
});

/** As the portal lists them: newest first. */
const archive = [
  summary(4, "PLAN", "PHASE_MOVED_ON", 20_400, "2026-10-01T10:30:00Z"),
  summary(3, "PLAN", "PHASE_STARTED", 812, "2026-10-01T10:05:00Z"),
  summary(1, "RESEARCH", "PHASE_MOVED_ON", 1_234_567, "2026-10-01T09:40:00Z"),
];

describe("numberArchive", () => {
  it("numbers the archive from the oldest, whatever order the portal lists it in", () => {
    expect(numberArchive(archive).map((log) => [log.number, log.epoch])).toEqual([
      [1, 1],
      [2, 3],
      [3, 4],
    ]);
  });
});

describe("pickArchived", () => {
  const numbered = numberArchive(archive);

  it("takes a number from the list", () => {
    expect(pickArchived(numbered, "2")?.epoch).toBe(3);
  });

  it("takes an id, in any case", () => {
    expect(pickArchived(numbered, " 00000000-0000-0000-0000-00000000000F ".replace("F", "4"))?.number).toBe(3);
  });

  it("finds nothing for a number past the list or an id it does not have", () => {
    expect(pickArchived(numbered, "4")).toBeUndefined();
    expect(pickArchived(numbered, "0")).toBeUndefined();
    expect(pickArchived(numbered, "00000000-0000-0000-0000-000000000009")).toBeUndefined();
  });
});

describe("latestOfPhase", () => {
  it("is the phase's newest archived log", () => {
    expect(latestOfPhase(numberArchive(archive), "PLAN")?.number).toBe(3);
    expect(latestOfPhase(numberArchive(archive), "IMPLEMENT")).toBeUndefined();
  });
});

describe("rendering the archive", () => {
  it("sizes a log as the card does", () => {
    expect([sizeLabel(812), sizeLabel(20_400), sizeLabel(1_234_567)]).toEqual(["812 chars", "20K chars", "1.2M chars"]);
  });

  it("describes one archived log on a line", () => {
    expect(describeArchived(numberArchive(archive)[2])).toBe("#3 · PLAN · moved on · 2026-10-01 10:30 UTC · 20K chars");
  });

  it("lists the archive from the oldest, the current log last", () => {
    expect(renderArchive(numberArchive(archive), "IMPLEMENT").split("\n")).toEqual([
      "#  PHASE      WHY            ARCHIVED              SIZE",
      "1  RESEARCH   moved on       2026-10-01 09:40 UTC  1.2M chars",
      "2  PLAN       started again  2026-10-01 10:05 UTC  812 chars",
      "3  PLAN       moved on       2026-10-01 10:30 UTC  20K chars",
      "   IMPLEMENT  current",
    ]);
  });
});
