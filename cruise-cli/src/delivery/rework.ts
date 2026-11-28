import type { DeliveryTaskResponse } from "../api/types.js";
import { restartablePhases } from "./rules.js";

/**
 * What a full rework of `task` from `from` will do, for the confirmation: per repository in `scope` (all of them when
 * undefined) whether a pull request and a branch go, then what stays and what is thrown away. It describes the task as
 * read; the portal decides per repository when it runs, and an attempt an external agent owns keeps both.
 */
export function reworkSummary(task: DeliveryTaskResponse, from: string, scope: string[] | undefined): string[] {
  const inScope = task.repoTargets.filter((target) => !scope || scope.includes(target.repo));
  const outside = task.repoTargets.filter((target) => scope && !scope.includes(target.repo)).map((target) => target.repo);
  const lines = [`Full rework of ${task.issueKey} from ${from} (now ${task.phase} · ${task.phaseStatus}):`];
  for (const target of inScope) {
    if (target.prUrl) lines.push(`  ${target.repo}: pull request ${target.prUrl} closed, branch ${target.branch} deleted`);
    else if (target.branchCreated) lines.push(`  ${target.repo}: branch ${target.branch} deleted`);
    // The portal asks GitHub too: an older agent run pushed its branch without the task recording it.
    else lines.push(`  ${target.repo}: branch ${target.branch} deleted if it was pushed`);
  }
  const phases = restartablePhases(task);
  const earlier = phases.slice(0, phases.indexOf(from));
  if (earlier.length) lines.push(`  Kept: the documents of ${earlier.join(", ")}`);
  if (outside.length) lines.push(`  Outside the scope, untouched: ${outside.join(", ")}`);
  lines.push(`  Thrown away: the documents of ${from} and every later phase, and the task's log`);
  if (task.phaseStatus === "RUNNING") lines.push("  The session running now is stopped first.");
  if (task.externalRun) lines.push("  An attempt an external agent owns keeps its pull request and branch; the agent starts over on them.");
  return lines;
}
