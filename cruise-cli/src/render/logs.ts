import type { NumberedLog } from "../delivery/logs.js";
import { renderTable } from "./table.js";
import { formatUtc } from "./time.js";

/** Why the task's log was replaced, in the card's words. */
const REASONS: Record<string, string> = {
  PHASE_MOVED_ON: "moved on",
  PHASE_STARTED: "started again",
  PHASES_CHANGED: "phases changed",
  FULL_REWORK: "full rework",
};

function reasonLabel(reason: string): string {
  return REASONS[reason] ?? reason.toLowerCase().replace(/_/g, " ");
}

/** A log's size as the card shows it: "812 chars", "20K chars", "1.2M chars". */
export function sizeLabel(length: number): string {
  if (length < 1000) return `${length} chars`;
  if (length < 1_000_000) return `${Math.round(length / 1000)}K chars`;
  return `${(length / 1_000_000).toFixed(1)}M chars`;
}

/** One archived log on a line: "#3 · PLAN · moved on · 2026-10-01 10:30 UTC · 20K chars". */
export function describeArchived(log: NumberedLog): string {
  return [`#${log.number}`, log.phase, reasonLabel(log.reason), formatUtc(log.archivedAt), sizeLabel(log.length)].join(" · ");
}

type Row = { number: string; phase: string; why: string; archived: string; size: string };

/** `cruise log --list`: the archived logs from the oldest, then the current one, which belongs to `currentPhase`. */
export function renderArchive(numbered: NumberedLog[], currentPhase: string): string {
  const rows: Row[] = [
    ...numbered.map((log) => ({
      number: String(log.number),
      phase: log.phase,
      why: reasonLabel(log.reason),
      archived: formatUtc(log.archivedAt),
      size: sizeLabel(log.length),
    })),
    { number: "", phase: currentPhase, why: "current", archived: "", size: "" },
  ];
  return renderTable<Row>(
    [
      { header: "#", value: (row) => row.number },
      { header: "PHASE", value: (row) => row.phase },
      { header: "WHY", value: (row) => row.why },
      { header: "ARCHIVED", value: (row) => row.archived },
      { header: "SIZE", value: (row) => row.size },
    ],
    rows,
  );
}
