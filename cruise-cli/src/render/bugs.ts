import type { BugFix, BugFixPr, TaskBug } from "../api/types.js";

const MIN_WIDTH = 10;

function prLine(pr: BugFixPr, indent: string, repoWidth: number): string | null {
  if (!pr.prUrl) return null;
  const state = pr.merged ? "merged" : pr.closed ? "closed" : `approvals ${pr.approvalCount} (${pr.humanApprovalCount} human)`;
  return `${indent}${pr.repo.padEnd(repoWidth)}  ${pr.prUrl} · ${state}`;
}

function fixLines(fix: BugFix | undefined, indent: string): string[] {
  if (!fix) return [`${indent}no fix yet`];
  const requests = fix.feedback.length;
  const facts = [
    `fix ${fix.status}`,
    fix.reworkCount > 0 ? `rework #${fix.reworkCount}` : null,
    requests > 0 ? `${requests} change request${requests === 1 ? "" : "s"}` : null,
  ].filter(Boolean);
  const repoWidth = Math.max(0, ...fix.prs.map((pr) => pr.repo.length));
  return [`${indent}${facts.join(" · ")}`, ...fix.prs.map((pr) => prLine(pr, indent, repoWidth)).filter((line): line is string => line !== null)];
}

/**
 * The Bugs tab: each acceptance bug with its Jira facts and, under it, its fix. Like the tab, only the bugs Jira lists
 * now; a fix of a bug no longer linked is left out.
 */
export function renderBugs(key: string, bugs: TaskBug[], fixes: BugFix[]): string {
  if (bugs.length === 0) return `No acceptance bugs linked to ${key}.`;
  const byBug = new Map(fixes.map((fix) => [fix.bugKey, fix]));
  const width = Math.max(MIN_WIDTH, ...bugs.map((bug) => bug.key.length + 2));
  const indent = " ".repeat(width);
  return bugs
    .flatMap((bug) => [
      `${bug.key.padEnd(width)}${bug.summary}`,
      `${indent}${bug.issueType} · ${bug.status} · ${bug.assignee ?? "nobody"}`,
      ...fixLines(byBug.get(bug.key), indent),
    ])
    .join("\n");
}
