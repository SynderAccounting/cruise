import type { BugFix } from "../api/types.js";
import { refuse, type Refusal } from "./rules.js";

/** The Bugs tab's buttons on a fix: Retry, Rework, Request changes and its Full rework. */
export type FixAction = "retry" | "rework" | "changes" | "full-rework";
export type FixPlan = { kind: "go"; fix: BugFix } | Refusal;

/** The statuses whose pull request people review: MONITORING (open, watched for reviews) and MERGED. */
const REVIEWED = ["MONITORING", "MERGED"];

/**
 * What a `cruise bugfix` action does, mirroring the Bugs tab, which offers each button in these statuses only: Retry on
 * a FAILED fix, Rework on a MERGED one, Request changes and Full rework on one being MONITORED or MERGED (Request changes
 * on a merged fix is a rework with the comment). The portal checks less: it would retry a fix in any status but RUNNING.
 */
export function fixPlan(key: string, bugKey: string, fix: BugFix | undefined, action: FixAction, { feedback }: { feedback?: string }): FixPlan {
  if (!fix) return refuse(`${bugKey} has no fix on ${key}. See \`cruise bugs ${key}\`.`);
  const { status } = fix;
  const theFix = `the fix of ${bugKey} is ${status}`;
  switch (action) {
    case "retry":
      if (status !== "FAILED") return refuse(`Nothing to retry: ${theFix}.`);
      break;
    case "rework":
      if (status !== "MERGED") {
        const changes = status === "MONITORING" ? ` Request changes on its pull request with \`cruise bugfix changes ${key} ${bugKey} -m "…"\`.` : "";
        return refuse(`Rework is for a merged fix, and ${theFix}.${changes}`);
      }
      break;
    case "changes":
      if (!REVIEWED.includes(status)) {
        const retry = status === "FAILED" ? ` Retry it with \`cruise bugfix retry ${key} ${bugKey}\`.` : "";
        return refuse(`Request changes is for a fix whose pull request is monitored or merged, and ${theFix}.${retry}`);
      }
      if (!feedback || feedback.length < 5) return refuse('Say what must change: -m "<text>" or -F <file>, at least 5 characters.');
      break;
    case "full-rework":
      if (!REVIEWED.includes(status)) return refuse(`Full rework is for a fix whose pull request is monitored or merged, and ${theFix}.`);
      break;
  }
  return { kind: "go", fix };
}

/** What a full rework of `fix` will do, for the confirmation: its open pull requests close and their branches go; merged ones stay. */
export function fullReworkSummary(key: string, fix: BugFix): string[] {
  const rework = fix.reworkCount > 0 ? `, rework #${fix.reworkCount}` : "";
  const lines = [`Full rework of the fix of ${fix.bugKey} on ${key} (now ${fix.status}${rework}):`];
  for (const pr of fix.prs) {
    if (!pr.prUrl) continue;
    lines.push(pr.merged ? `  ${pr.repo}: pull request ${pr.prUrl} is merged and stays` : `  ${pr.repo}: pull request ${pr.prUrl} closed, its branch deleted`);
  }
  lines.push("  Thrown away: the current attempt. A fresh one starts on a new branch, after the fixes queued before it.");
  return lines;
}
