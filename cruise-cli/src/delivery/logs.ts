import type { ArchivedLogSummary } from "../api/types.js";

/** An archived log with its number in `cruise log --list`. */
export interface NumberedLog extends ArchivedLogSummary {
  number: number;
}

/**
 * The archive oldest first, numbered from 1. The portal lists it newest first; counting from the oldest keeps a number on
 * the same log as the task archives more, since the archive only grows while the task lives.
 */
export function numberArchive(summaries: ArchivedLogSummary[]): NumberedLog[] {
  return [...summaries].sort((a, b) => a.epoch - b.epoch).map((summary, index) => ({ ...summary, number: index + 1 }));
}

/** The archived log `value` names: its number in `--list`, or its id in any case. */
export function pickArchived(numbered: NumberedLog[], value: string): NumberedLog | undefined {
  const wanted = value.trim().toLowerCase();
  if (/^\d+$/.test(wanted)) return numbered.find((log) => log.number === Number(wanted));
  return numbered.find((log) => log.id.toLowerCase() === wanted);
}

/** `phase`'s newest archived log. */
export function latestOfPhase(numbered: NumberedLog[], phase: string): NumberedLog | undefined {
  return numbered.filter((log) => log.phase === phase).at(-1);
}
