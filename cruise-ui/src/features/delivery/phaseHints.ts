import hints from "./phase-hints.json";

/** What a phase is, for the people in it: what Cruise does there, what it needs from them, and the document it leaves. */
export interface PhaseHint {
  cruise: string;
  you: string;
  document: string | null;
}

/**
 * The phases' hints, from the one file they are written in (`phase-hints.json`): the task page's ⓘ and Progress show them, and
 * the guide's table of phases says the same — `npm run lint` fails when the two differ (`scripts/check-phase-table.mjs`).
 */
const PHASE_HINTS: Partial<Record<string, PhaseHint>> = hints;

/** [phase]'s hint; none for a phase the file has no entry for, which then shows no ⓘ and no hint under Progress. */
export function phaseHint(phase: string): PhaseHint | undefined {
  return PHASE_HINTS[phase];
}
