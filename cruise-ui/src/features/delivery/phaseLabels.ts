import type { DeliveryPhase } from "./api";

/**
 * How a phase is written for people — the one place it is spelled out.
 *
 * Deriving it from the enum name does not work: `TEST_RESULT` capitalised naively reads "Test_result",
 * and QA is an initialism rather than a word. Three screens showed three different spellings before
 * this existed (the card, the dashboard, the agents tab).
 */
export const phaseLabels: Record<DeliveryPhase, string> = {
  RESEARCH: "Research",
  DESIGN: "Design",
  PLAN: "Plan",
  IMPLEMENT: "Implement",
  REVIEW: "Review",
  PREPARATION: "Preparation",
  TESTING: "Testing",
  TEST_RESULT: "Test result",
  DONE: "Done",
};

/**
 * The label for a phase that arrives as a plain string — the dashboard's aggregates and the agent
 * registry both carry phase names untyped. An unknown value is title-cased rather than dropped, so a
 * phase added on the server shows up readably here before this file catches up.
 */
export function phaseLabel(phase: string): string {
  const known = phaseLabels[phase as DeliveryPhase];
  if (known) return known;
  return phase
    .split("_")
    .map((word) => word.charAt(0) + word.slice(1).toLowerCase())
    .join(" ");
}
