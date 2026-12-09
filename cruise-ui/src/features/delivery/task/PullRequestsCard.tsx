import { GitMerge, RefreshCw, X } from "lucide-react";
import type { DeliveryTask, PullRequestMergeResult, RepoTargetInfo } from "../api";
import { cn } from "@/shared/ui/utils";
import { Tooltip } from "@/shared/ui/Tooltip";
import { Refusal } from "@/shared/ui/Refusal";
import { checkedAgo, mergeMethodName, prLabel } from "./model";

/** Whether an unwatched pull request's PR Info is still read on its own: open or never read, on a task not done. */
function stillRead(rt: RepoTargetInfo, taskDone: boolean): boolean {
  return !taskDone && rt.prState !== "MERGED" && rt.prState !== "CLOSED";
}

function lastCheckDetail(rt: RepoTargetInfo, taskDone: boolean): string {
  if (!rt.lastReviewCheck) {
    if (rt.reviewMonitorActive) return "The review monitor has not reached this pull request yet — it runs every few minutes.";
    return stillRead(rt, taskDone)
      ? "This pull request has not been read yet — its PR Info is read within a few minutes."
      : "This pull request has never been checked, and nothing reads it on its own. Refresh reads it now.";
  }
  const when = new Date(rt.lastReviewCheck).toLocaleString();
  const who = rt.reviewMonitorActive
    ? "The monitor is watching it — approvals, review comments and PR Info are re-read on every pass."
    : stillRead(rt, taskDone)
      ? "The review monitor is not watching it (it stops once QA starts), but its PR Info is still re-read every few minutes until the task is done. Refresh re-reads everything now."
      : "Nothing reads it on its own any more — the pull request is merged or closed, or the task is done. Refresh still re-reads it.";
  return `Last read from GitHub: ${when}. ${who}`;
}

function approvalDetail(rt: RepoTargetInfo, threshold: number): string {
  if (rt.approvalCount >= threshold && rt.humanApprovalCount === 0) return "Waiting for a human approval — bot approvals do not release the task.";
  // Reviewers are requested when the task enters Review, so "0 approvals" and "nobody has been asked yet" are different
  // states that look identical without this line.
  const asked = rt.reviewersRequested ? `Review requested from ${rt.reviewersRequested}.` : "No reviewers requested yet.";
  const recommended = rt.recommendedReviewers ? ` Recommended by the agent: ${rt.recommendedReviewers}.` : "";
  return `${asked}${recommended} Approvals last read from GitHub: ${rt.lastReviewCheck ? new Date(rt.lastReviewCheck).toLocaleString() : "never"}.`;
}

interface Chip {
  text: string;
  tone: string;
  hint: string;
}

const CHIP = {
  red: "bg-red-100 text-red-700",
  amber: "bg-amber-100 text-amber-800",
  green: "bg-green-100 text-green-700",
  blue: "bg-blue-100 text-blue-700",
  gray: "bg-gray-100 text-gray-700",
  purple: "bg-purple-100 text-purple-700",
};

/** What the portal last read about one pull request, as chips: conflicts, threads, build and approvals — or Merged / Closed. */
function chipsOf(rt: RepoTargetInfo, threshold: number): Chip[] {
  if (rt.prState === "MERGED") return [{ text: "Merged", tone: CHIP.purple, hint: "The pull request is merged — the review monitor stops watching it." }];
  if (rt.prState === "CLOSED") return [{ text: "Closed", tone: CHIP.gray, hint: "The pull request was closed without merging — the review monitor stops watching it." }];
  const chips: Chip[] = [];
  // `== null`: a field the response leaves out is as unknown as an explicit null, and never a green "no conflicts".
  if (rt.prConflicts === true) chips.push({ text: "Conflicts", tone: CHIP.red, hint: "At the last check the branch had conflicts with its base on GitHub." });
  else if (rt.prConflicts === false) chips.push({ text: "No conflicts", tone: CHIP.green, hint: "At the last check GitHub could merge the branch into its base without conflicts." });
  if ((rt.prUnresolvedThreads ?? 0) > 0) {
    chips.push({ text: `${rt.prUnresolvedThreads} unresolved`, tone: CHIP.amber, hint: "Review conversations nobody has resolved on GitHub — outdated and bot ones count too, as in GitHub's merge box." });
  }
  if (rt.prReviewRounds != null && rt.reviewRoundsAllowed != null) {
    const atLimit = rt.prReviewRounds >= rt.reviewRoundsAllowed;
    chips.push({
      text: `Review round ${rt.prReviewRounds}/${rt.reviewRoundsAllowed}`,
      tone: atLimit ? CHIP.amber : CHIP.gray,
      hint: atLimit
        ? "The pull request had every review round it may: its new comments wait until someone lets Cruise go on."
        : "Review rounds so far — a reviewer's questions, then the answer of Cruise or of the account that opened the pull request.",
    });
  }
  if (rt.prCiState === "SUCCESS") chips.push({ text: "Build passed", tone: CHIP.green, hint: "At the last check nothing had failed and nothing was still running on the branch head." });
  else if (rt.prCiState === "FAILURE") chips.push({ text: "Build failed", tone: CHIP.red, hint: "At the last check a CI check on the branch head had failed." });
  else if (rt.prCiState === "PENDING") chips.push({ text: "Build running", tone: CHIP.blue, hint: "At the last check CI was still running on the branch head." });
  else if (rt.prCiState === "NONE") chips.push({ text: "No CI", tone: CHIP.gray, hint: "At the last check no CI status or check had reported on the branch head." });
  const met = rt.approvalCount >= threshold;
  chips.push({
    text: `Approvals ${rt.approvalCount}/${threshold}${rt.approvalCount > 0 ? ` · ${rt.humanApprovalCount} human` : ""}`,
    tone: met && rt.humanApprovalCount > 0 ? CHIP.green : met ? CHIP.amber : CHIP.gray,
    hint: approvalDetail(rt, threshold),
  });
  return chips;
}

/** Whether a pull request is still open as the portal last read it — or not read yet. */
function isOpen(rt: RepoTargetInfo): boolean {
  return !!rt.prUrl && rt.prState !== "MERGED" && rt.prState !== "CLOSED";
}

const RESULT_TEXT: Record<PullRequestMergeResult["outcome"], { label: string; tone: string }> = {
  MERGED: { label: "Merged", tone: "text-purple-700" },
  SKIPPED: { label: "Skipped", tone: "text-muted" },
  FAILED: { label: "Not merged", tone: "text-red-700" },
};

/** Merge from Cruise on the card: what the page needs to offer it, and what the last merge answered. */
export interface MergeControls {
  pending: boolean;
  /** One repository's pull request, or every ready one for null (Merge all); the page asks first. */
  onMerge: (repo: string | null) => void;
  results: PullRequestMergeResult[] | null;
  onDismissResults: () => void;
}

/** What the last Merge or Merge all did, per repository, until dismissed. */
function MergeResults({ results, onDismiss }: { results: PullRequestMergeResult[]; onDismiss: () => void }) {
  return (
    <div role="status" className="flex items-start gap-3 border-b border-border-soft bg-sunken px-4 py-2.5 text-[13px]">
      <ul className="min-w-0 flex-1 space-y-0.5">
        {results.map((r) => (
          <li key={r.repo} className="[overflow-wrap:anywhere]">
            <span className="font-mono">{r.pullRequest}</span> — <span className={cn("font-semibold", RESULT_TEXT[r.outcome].tone)}>{RESULT_TEXT[r.outcome].label}</span>
            {r.reason && <span className="text-fg-2">: {r.reason}</span>}
          </li>
        ))}
      </ul>
      <button type="button" onClick={onDismiss} aria-label="Dismiss the merge results" className="text-muted hover:text-fg">
        <X className="h-4 w-4" aria-hidden="true" />
      </button>
    </div>
  );
}

const MERGE_BUTTON = "inline-flex items-center gap-1 rounded-md border px-2.5 py-1 text-xs font-semibold";

/**
 * Pull requests: one row per repository — its PR, branch, what GitHub last said about it, and when that was
 * read — with Refresh and Edit repositories. Before any PR it says who opens one. For the project's Lead, where the project
 * merges from Cruise and the review is approved, each open pull request has Merge — inert with why while it is not ready —
 * and the header Merge all.
 */
export function PullRequestsCard({
  task: t,
  approvalThreshold,
  refreshing,
  onRefresh,
  onEditRepos,
  onSetRepos,
  merge,
}: {
  task: DeliveryTask;
  approvalThreshold: number;
  refreshing: boolean;
  onRefresh: () => void;
  onEditRepos: () => void;
  onSetRepos: () => void;
  merge: MergeControls;
}) {
  const isRunning = t.phaseStatus === "RUNNING";
  const isDone = t.phase === "DONE";
  const prs = t.repoTargets.filter((rt) => rt.prUrl);
  // Merge is offered by the server alone: to the project's Lead, where the project merges from Cruise, in the window.
  const mergeable = !!t.mergeEnabled && !isDone;
  const openPrs = prs.filter(isOpen);
  const ready = openPrs.filter((rt) => !rt.mergeRefusal);
  const scopeRepos = t.reworkRepos ?? t.repoTargets.map((rt) => rt.repo);
  // Why you may not act on the task at all, by the server's rule: every button here says it.
  const refusal = t.actionRefusal ?? null;
  const editBlocked = refusal ?? (isRunning ? "Cannot change repositories while a phase is running" : isDone ? "The task is done" : null);
  const mergeAllBlocked = refusal ?? (ready.length === 0 ? "No pull request is ready to merge — each one says why." : null);
  return (
    <section aria-label="Pull requests" className="overflow-hidden rounded-xl border border-border bg-surface">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border-soft px-4 py-3">
        <h2 className="text-[15px] font-semibold text-fg">
          Pull requests <span className="font-normal text-muted">· {prs.length}</span>
          {mergeable && <span className="ml-2 text-xs font-normal text-muted">Merging: {mergeMethodName(t.mergeMethod)}</span>}
        </h2>
        <div className="flex items-center gap-3 text-[13px]">
          {mergeable && openPrs.length > 0 && (
            <Refusal reason={mergeAllBlocked} side="bottom">
              {(refused) => (
                <button
                  type="button"
                  {...refused}
                  aria-disabled={!!mergeAllBlocked || merge.pending || undefined}
                  onClick={() => !mergeAllBlocked && !merge.pending && merge.onMerge(null)}
                  className={cn(
                    MERGE_BUTTON,
                    !mergeAllBlocked ? "border-green-600 bg-green-600 text-white hover:bg-green-700" : "cursor-not-allowed border-border text-faint",
                  )}
                >
                  <GitMerge className="h-3.5 w-3.5" aria-hidden="true" />
                  Merge all ({ready.length})
                </button>
              )}
            </Refusal>
          )}
          {t.currentRepoIndex > 0 && isRunning && <span className="text-blue-700">running repository {t.currentRepoIndex + 1}/{scopeRepos.length}</span>}
          {prs.length > 0 && (
            <Refusal reason={refusal} side="bottom">
              {(refused) => (
                <button
                  type="button"
                  {...refused}
                  onClick={() => !refusal && onRefresh()}
                  disabled={refreshing}
                  title={refusal ? undefined : "Re-read the pull requests on GitHub now — approvals, conflicts, review conversations and the build."}
                  className={cn("inline-flex items-center gap-1 font-medium disabled:opacity-50", refusal ? "cursor-not-allowed text-faint" : "text-link hover:underline")}
                >
                  <RefreshCw className={cn("h-3.5 w-3.5", refreshing && "animate-spin")} aria-hidden="true" />
                  Refresh
                </button>
              )}
            </Refusal>
          )}
          {t.repoTargets.length > 0 ? (
            <Refusal reason={editBlocked} side="bottom">
              {(refused) => (
                <button
                  type="button"
                  {...refused}
                  onClick={() => !editBlocked && onEditRepos()}
                  className={cn("font-medium", editBlocked ? "cursor-not-allowed text-faint" : "text-link hover:underline")}
                >
                  Edit repositories
                </button>
              )}
            </Refusal>
          ) : (
            !isDone && (
              <Refusal reason={refusal} side="bottom">
                {(refused) => (
                  <button
                    type="button"
                    {...refused}
                    onClick={() => !refusal && onSetRepos()}
                    className={cn("font-medium", refusal ? "cursor-not-allowed text-faint" : "text-link hover:underline")}
                  >
                    Set repositories
                  </button>
                )}
              </Refusal>
            )
          )}
        </div>
      </div>
      {merge.results && <MergeResults results={merge.results} onDismiss={merge.onDismissResults} />}
      {t.repoTargets.length === 0 ? (
        <p className="px-4 py-3.5 text-[13px] text-muted">No repositories on this task yet — nothing can run until one is set.</p>
      ) : (
        <ul className="divide-y divide-border-soft">
          {t.repoTargets.map((rt) => {
            const isCurrent = isRunning && scopeRepos[t.currentRepoIndex] === rt.repo;
            const outOfScope = t.reworkRepos !== null && !t.reworkRepos.includes(rt.repo);
            return (
              <li key={rt.repo} className="flex flex-wrap items-center gap-x-5 gap-y-2.5 px-4 py-3">
                <div className="flex min-w-0 flex-[1_1_220px] flex-col gap-0.5">
                  <div className="flex flex-wrap items-baseline gap-x-2.5 gap-y-1">
                    {isCurrent && <span aria-label="Running now" className="h-1.5 w-1.5 shrink-0 animate-pulse self-center rounded-full bg-blue-500" />}
                    <span className={cn("font-mono text-[13px]", outOfScope ? "text-faint" : "text-fg")}>{rt.repo}</span>
                    {rt.prUrl ? (
                      <a href={rt.prUrl} target="_blank" rel="noopener noreferrer" className="font-semibold text-link hover:underline">
                        {prLabel(rt.prUrl)}
                      </a>
                    ) : (
                      <span className="text-[13px] text-muted">no PR yet</span>
                    )}
                    {outOfScope && (
                      <Tooltip content="This rework does not apply to this repository — its branch and pull request are untouched." side="top">
                        <span className="rounded bg-gray-100 px-1 py-0.5 text-[10px] text-gray-600">out of scope</span>
                      </Tooltip>
                    )}
                  </div>
                  <span className="truncate font-mono text-xs text-muted" title={rt.branch}>
                    {rt.branch}
                    {rt.branchCreated ? "" : " · not created yet"}
                  </span>
                </div>
                {rt.prUrl && (
                  <>
                    <div className="flex flex-wrap gap-1.5">
                      {chipsOf(rt, approvalThreshold).map((c) => (
                        <Tooltip key={c.text} content={c.hint} side="top">
                          <span className={cn("rounded-md px-2 text-xs font-semibold leading-5", c.tone)}>{c.text}</span>
                        </Tooltip>
                      ))}
                    </div>
                    <Tooltip content={lastCheckDetail(rt, isDone)} side="top">
                      <span className="inline-flex items-center gap-1.5 text-xs text-faint">
                        {rt.reviewMonitorActive && <span aria-label="Watched by the review monitor" className="h-1.5 w-1.5 animate-pulse rounded-full bg-green-500" />}
                        {rt.lastReviewCheck ? `checked ${checkedAgo(rt.lastReviewCheck)}` : "not checked yet"}
                      </span>
                    </Tooltip>
                    {mergeable && isOpen(rt) && (
                      <Refusal reason={refusal ?? rt.mergeRefusal} side="top" className="ml-auto">
                        {(refused) => (
                          // aria-disabled, not disabled: a disabled button gets no hover, and its tooltip is why it is inert.
                          <button
                            type="button"
                            {...refused}
                            aria-disabled={!!(refusal ?? rt.mergeRefusal) || merge.pending || undefined}
                            onClick={() => !(refusal ?? rt.mergeRefusal) && !merge.pending && merge.onMerge(rt.repo)}
                            className={cn(
                              MERGE_BUTTON,
                              (refusal ?? rt.mergeRefusal)
                                ? "cursor-not-allowed border-border text-faint"
                                : "border-green-600 text-green-700 hover:bg-green-50 dark:hover:bg-green-950",
                            )}
                          >
                            <GitMerge className="h-3.5 w-3.5" aria-hidden="true" />
                            Merge
                          </button>
                        )}
                      </Refusal>
                    )}
                  </>
                )}
              </li>
            );
          })}
        </ul>
      )}
      {prs.length === 0 && t.repoTargets.length > 0 && !isDone && (
        <p className="border-t border-border-soft px-4 py-3 text-[13px] text-muted">
          No pull request yet — Implement opens one in <span className="font-mono">{t.repoTargets.map((rt) => rt.repo).join(", ")}</span>.
        </p>
      )}
    </section>
  );
}
