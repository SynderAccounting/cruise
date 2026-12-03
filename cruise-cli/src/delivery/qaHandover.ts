import type { DeliveryTaskResponse } from "../api/types.js";

/**
 * The review was approved and the portal is working out the QA hand-over fields before it moves the task to QA: RUNNING,
 * but no phase of the task runs. Not `handingOver` in delivery/rules, which is a phase between two repositories.
 */
export function qaHandoverRunning(task: DeliveryTaskResponse): boolean {
  return task.phaseStatus === "RUNNING" && task.jiraHandover?.state === "RUNNING";
}

/**
 * The QA hand-over an approval started could not finish: the task stays in its phase, which waits for approval again, and
 * the portal keeps the reason on the card until the task moves on or another run starts there.
 */
export function qaHandoverFailed(task: DeliveryTaskResponse): boolean {
  return task.phaseStatus === "WAITING_APPROVAL" && task.jiraHandover?.state === "FAILED";
}

/** What a failed QA hand-over says, and the card's two ways on: approve again, which retries it, or fill the fields in by hand. */
export function qaHandoverFailure(task: DeliveryTaskResponse): string {
  const { issueKey: key, phase } = task;
  const reason = task.jiraHandover?.error ? `: ${task.jiraHandover.error}` : "";
  return `The QA hand-over of ${key} failed${reason} — ${phase} waits for approval. Retry it with \`cruise approve ${key}\`, or fill the fields in by hand on the card.`;
}
