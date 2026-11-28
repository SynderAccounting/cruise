import { useState } from "react";
import { AlertTriangle, CheckCircle2, FlaskConical, GitMerge, Info, MessageSquare, RefreshCw, Wrench } from "lucide-react";
import type { DeliveryPhase, DeliveryTask, RepoTargetInfo } from "../api";
import { useQaStatus } from "../hooks";
import { cn } from "@/shared/ui/utils";
import { Tooltip } from "@/shared/ui/Tooltip";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { mergeMethodName, PHASES, prLabel } from "./model";

const CANCEL = "rounded-lg border border-border-strong bg-surface px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken";
const SUBMIT = "inline-flex items-center justify-center gap-1.5 rounded-lg px-4 py-2 text-sm font-semibold text-white disabled:opacity-50";

export function RepoPickerDialog({
  mode,
  availableRepos,
  targets,
  isPending,
  onClose,
  onConfirm,
  returnFocus,
}: {
  mode: "start" | "edit";
  availableRepos: string[];
  targets: RepoTargetInfo[];
  isPending: boolean;
  onClose: () => void;
  onConfirm: (repos: string[]) => void;
  returnFocus?: HTMLElement | null;
}) {
  const current = targets.map((rt) => rt.repo);
  const [selected, setSelected] = useState<string[]>(current);
  const toggle = (r: string) => setSelected((s) => (s.includes(r) ? s.filter((x) => x !== r) : [...s, r]));
  // A repo already on the task stays listed even after it leaves the configured Target repos.
  const options = Array.from(new Set([...current, ...availableRepos]));
  const dropped = targets.filter((rt) => !selected.includes(rt.repo));
  return (
    <ResponsiveDialog
      title={mode === "start" ? "Set repositories" : "Edit repositories"}
      description={
        mode === "start"
          ? "This task has no repositories (none came from Jira). Pick the ones the AI works in — they are added and the phase starts."
          : "Pick the repositories the AI works in. Unchecking one drops it for real — its PR is closed on GitHub and its branch deleted."
      }
      onClose={onClose}
      returnFocus={returnFocus}
    >
      <div className="max-h-72 space-y-1 overflow-auto rounded-lg border border-border p-2">
        {options.length === 0 ? (
          <p className="p-2 text-sm text-muted">No repositories configured — set Target repos in Settings.</p>
        ) : (
          options.map((r) => (
            <label key={r} className="flex min-h-10 cursor-pointer items-center gap-2 rounded px-2 hover:bg-sunken">
              <input type="checkbox" checked={selected.includes(r)} onChange={() => toggle(r)} />
              <span className="font-mono text-sm text-fg">{r}</span>
            </label>
          ))
        )}
      </div>
      {dropped.length > 0 && (
        <div className="rounded-lg border border-amber-200 bg-amber-50 p-2.5">
          <p className="text-xs font-medium text-amber-800">Removing {dropped.map((rt) => rt.repo).join(", ")}</p>
          <ul className="mt-1 space-y-0.5 text-xs text-amber-800">
            {dropped.map((rt) => (
              <li key={rt.repo}>
                {rt.prUrl
                  ? `${prLabel(rt.prUrl)} in ${rt.repo} will be closed on GitHub and branch ${rt.branch} deleted.`
                  : `${rt.repo}: branch ${rt.branch} and its worktrees will be deleted.`}
              </li>
            ))}
          </ul>
        </div>
      )}
      <DialogActions>
        <button type="button" onClick={onClose} className={CANCEL}>
          Cancel
        </button>
        <button type="button" disabled={selected.length === 0 || isPending} onClick={() => onConfirm(selected)} className={cn(SUBMIT, "bg-blue-600 hover:bg-blue-700 dark:hover:bg-blue-500")}>
          {isPending ? "Saving…" : mode === "start" ? "Add & Start" : "Save"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}

export function StartQaDialog({
  taskId,
  issueKey,
  inJira,
  onClose,
  onSubmit,
  isPending,
  returnFocus,
}: {
  taskId: string;
  issueKey: string;
  /**
   * False for a task with no Jira issue behind it — made in Cruise, or from a GitHub issue: the QA app deploys Jira issues
   * by their key, so only the manual mode is offered.
   */
  inJira: boolean;
  onClose: () => void;
  onSubmit: (mode: "MANUAL" | "AUTO", testServerNumber?: number) => void;
  isPending: boolean;
  returnFocus?: HTMLElement | null;
}) {
  const { data: qa, isLoading, isError } = useQaStatus(taskId, true);
  const [mode, setMode] = useState<"MANUAL" | "AUTO">("MANUAL");
  const [server, setServer] = useState<string>("auto");
  // Three distinct lock reasons — an unreachable QA app must not read as "not configured".
  const autoDisabled = !inJira || isLoading || isError || !qa?.configured;
  const autoDisabledHint = !inJira
    ? "The QA app deploys Jira issues, and this task has none — deploy it by hand"
    : isLoading
      ? "Checking the QA app…"
      : isError
        ? "QA app is unreachable — check the Test Server connection in Organization settings (Test connection)"
        : !qa?.configured
          ? "Set up the Test Server connection in Organization settings (app URL, account, paths) to enable"
          : null;
  const option = "flex min-h-12 items-center gap-2 rounded-lg border p-3 text-left text-sm";
  return (
    <ResponsiveDialog title={<>Start QA — <span className="font-mono text-blue-700">{issueKey}</span></>} onClose={onClose} width={512} returnFocus={returnFocus}>
      <div className="grid grid-cols-1 gap-2 tablet:grid-cols-2">
        <button type="button" onClick={() => setMode("MANUAL")} className={cn(option, mode === "MANUAL" ? "border-blue-500 bg-blue-50 text-blue-800" : "border-border text-fg-2 hover:bg-sunken")}>
          <Wrench className="h-4 w-4 shrink-0" aria-hidden="true" />
          <span className="font-medium">Manual deploy</span>
          <Tooltip content="A QA specialist deploys the task on the QA app themselves. The portal records the start and moves Jira to the QA-started status." side="bottom">
            <Info className="h-3.5 w-3.5 shrink-0 text-faint" aria-hidden="true" />
          </Tooltip>
        </button>
        <button
          type="button"
          disabled={autoDisabled}
          onClick={() => setMode("AUTO")}
          title={autoDisabledHint ?? undefined}
          className={cn(option, mode === "AUTO" ? "border-teal-500 bg-teal-50 text-teal-800" : "border-border text-fg-2 hover:bg-sunken", autoDisabled && "cursor-not-allowed opacity-40")}
        >
          <FlaskConical className="h-4 w-4 shrink-0" aria-hidden="true" />
          <span className="font-medium">Auto deploy</span>
          <Tooltip content="The portal asks the QA app to deploy this task (by its Jira key) to a test server, then moves Jira to the QA-started status." side="bottom">
            <Info className="h-3.5 w-3.5 shrink-0 text-faint" aria-hidden="true" />
          </Tooltip>
        </button>
      </div>
      {autoDisabledHint && !isLoading && <p className="-mt-2 text-xs text-amber-800">{autoDisabledHint}</p>}
      {mode === "MANUAL" && qa?.appUrl && (
        <p className="text-sm text-fg-2">
          Deploy at{" "}
          <a href={qa.appUrl} target="_blank" rel="noopener noreferrer" className="text-link hover:underline">
            {qa.appUrl}
          </a>
        </p>
      )}
      {mode === "AUTO" && (
        <div>
          <label htmlFor="start-qa-server" className="mb-1 block text-sm font-medium text-fg-2">
            Test server
          </label>
          {isLoading ? (
            <p className="text-sm text-faint">Loading the test servers…</p>
          ) : (
            <>
              <select id="start-qa-server" value={server} onChange={(e) => setServer(e.target.value)} className="input">
                <option value="auto">Auto (any free)</option>
                {(qa?.availableNumbers ?? []).map((n) => (
                  <option key={n} value={String(n)}>
                    Test server #{n}
                  </option>
                ))}
              </select>
              {(qa?.availableNumbers?.length ?? 0) === 0 && <p className="mt-1 text-xs text-amber-800">No free servers — the task will be queued.</p>}
            </>
          )}
        </div>
      )}
      <DialogActions>
        <button type="button" onClick={onClose} className={CANCEL}>
          Cancel
        </button>
        <button
          type="button"
          onClick={() => onSubmit(mode, mode === "AUTO" && server !== "auto" ? Number(server) : undefined)}
          disabled={isPending}
          className={cn(SUBMIT, "bg-blue-600 hover:bg-blue-700 dark:hover:bg-blue-500")}
        >
          {mode === "AUTO" ? "Deploy & start QA" : "Start QA"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}

type ChangeMode = "review" | "full";

const RESTARTABLE_PHASES: DeliveryPhase[] = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT"];

export function RequestChangesDialog({
  title,
  context,
  phases,
  currentPhase,
  onClose,
  onSubmitReview,
  onSubmitFullRework,
  isPending,
  reviewDisabled,
  qaMode,
  repoTargets,
  returnFocus,
}: {
  /** Heading suffix: "IMPLEMENT phase" (task) or the bug key (bugfix). */
  title: string;
  context: "task" | "bugfix";
  /** Task context only: the task's enabled phases (any order); filtered to restartable ones here. */
  phases?: DeliveryPhase[];
  /** Task context only: where the task is — a full rework starts over from it or an earlier phase, never a later one. */
  currentPhase?: DeliveryPhase;
  onClose: () => void;
  onSubmitReview: (comment: string, repos?: string[]) => void;
  onSubmitFullRework: (comment: string | undefined, fromPhase?: DeliveryPhase, repos?: string[]) => void;
  isPending: boolean;
  /** QA has no session to re-run in place — only Full rework applies there. */
  reviewDisabled?: boolean;
  /** On QA the review mode is a manual PR rework: comment is optional and it aborts a stuck agent. */
  qaMode?: boolean;
  /** Task context only: the task's repo targets in run order. Two or more of them offer a scope. */
  repoTargets?: RepoTargetInfo[];
  returnFocus?: HTMLElement | null;
}) {
  const [mode, setMode] = useState<ChangeMode>(reviewDisabled ? "full" : "review");
  const [comment, setComment] = useState("");
  // Starting over from a phase the task has not reached would skip the current one and its approval; the server refuses it.
  const restartable = (phases ?? []).filter((p) => RESTARTABLE_PHASES.includes(p) && (!currentPhase || PHASES.indexOf(p) <= PHASES.indexOf(currentPhase)));
  const [fromPhase, setFromPhase] = useState<DeliveryPhase>(restartable.includes("IMPLEMENT") ? "IMPLEMENT" : (restartable[restartable.length - 1] ?? "IMPLEMENT"));
  // A rework applies to every repository unless the operator narrows it here — submitting without touching this keeps
  // the behaviour from before the control existed.
  const allRepos = (repoTargets ?? []).map((rt) => rt.repo);
  const [selectedRepos, setSelectedRepos] = useState<string[]>(allRepos);
  const toggleRepo = (r: string) => setSelectedRepos((s) => (s.includes(r) ? s.filter((x) => x !== r) : [...s, r]));
  // One repository means nothing to choose: no scope is sent.
  const scopeRepos = allRepos.length > 1 ? selectedRepos : undefined;
  const canSubmit = (mode === "full" || qaMode || comment.trim().length >= 5) && (allRepos.length < 2 || selectedRepos.length > 0);

  const submit = () => {
    if (mode === "review") onSubmitReview(comment.trim(), scopeRepos);
    else onSubmitFullRework(comment.trim().length > 0 ? comment.trim() : undefined, context === "task" ? fromPhase : undefined, scopeRepos);
  };
  const option = "flex min-h-12 items-center gap-2 rounded-lg border p-3 text-left text-sm";
  const pick = (on: boolean, tone: string) => cn("rounded px-2.5 py-1.5 font-mono text-xs", on ? tone : "bg-gray-100 text-gray-600 hover:bg-gray-200");
  return (
    <ResponsiveDialog title={<>Request changes — <span className="font-mono text-amber-800">{title}</span></>} onClose={onClose} width={512} returnFocus={returnFocus}>
      <div className="grid grid-cols-1 gap-2 tablet:grid-cols-2">
        <button
          type="button"
          disabled={reviewDisabled}
          onClick={() => setMode("review")}
          className={cn(option, mode === "review" ? "border-blue-500 bg-blue-50 text-blue-800" : "border-border text-fg-2 hover:bg-sunken", reviewDisabled && "cursor-not-allowed opacity-40")}
        >
          <MessageSquare className="h-4 w-4 shrink-0" aria-hidden="true" />
          <span className="font-medium">{qaMode ? "QA rework of the PR" : "Changes by review"}</span>
          <Tooltip
            content={
              qaMode
                ? "Adds commits to the open PR on the same branch, following your comment. Nothing is deleted or rewritten. Left empty, the comment is taken from the latest Jira comments; a session still running on this task is stopped first."
                : reviewDisabled
                  ? "Not while the phase runs, and not after DONE — the attempt has to have stopped first."
                  : "Reworks the current attempt in place: same branch and PR, your comment guides the changes. Nothing is deleted."
            }
            side="bottom"
          >
            <Info className="h-3.5 w-3.5 shrink-0 text-faint" aria-hidden="true" />
          </Tooltip>
        </button>
        <button type="button" onClick={() => setMode("full")} className={cn(option, mode === "full" ? "border-red-500 bg-red-50 text-red-800" : "border-border text-fg-2 hover:bg-sunken")}>
          <AlertTriangle className="h-4 w-4 shrink-0" aria-hidden="true" />
          <span className="font-medium">Full rework</span>
          <Tooltip
            content={
              context === "task"
                ? "Closes open PR(s) • deletes the branches on GitHub and locally • wipes the attempt's state • restarts from the base branch. Docs of phases before the selected one are preserved."
                : "Closes open PR(s) • deletes the fix branches on GitHub and locally • wipes the attempt's state • restarts the fix from the task branch."
            }
            side="bottom"
          >
            <Info className="h-3.5 w-3.5 shrink-0 text-faint" aria-hidden="true" />
          </Tooltip>
        </button>
      </div>

      {mode === "full" && context === "task" && restartable.length > 0 && (
        <div>
          <p className="mb-1 text-sm font-medium text-fg-2">Redo starting from:</p>
          <div className="flex flex-wrap gap-2">
            {restartable.map((p) => (
              <button key={p} type="button" aria-pressed={fromPhase === p} onClick={() => setFromPhase(p)} className={pick(fromPhase === p, "bg-red-600 text-white")}>
                {p}
              </button>
            ))}
          </div>
          <p className="mt-1 text-xs text-muted">Docs of earlier phases are preserved.</p>
        </div>
      )}

      {allRepos.length > 1 && (
        <div>
          <p className="mb-1 text-sm font-medium text-fg-2">Repositories</p>
          <div className="flex flex-wrap gap-2">
            {allRepos.map((r) => (
              <button
                key={r}
                type="button"
                aria-pressed={selectedRepos.includes(r)}
                onClick={() => toggleRepo(r)}
                className={pick(selectedRepos.includes(r), mode === "full" ? "bg-red-600 text-white" : "bg-amber-600 text-white")}
              >
                {r}
              </button>
            ))}
          </div>
          <p className="mt-1 text-xs text-muted">
            {mode === "full" ? "Only these repositories lose their pull request and branch — the others keep theirs." : "Only these repositories re-run the phase — the others are left exactly as they are."}
          </p>
        </div>
      )}

      <div>
        <label htmlFor="request-changes-comment" className="mb-1 block text-sm font-medium text-fg-2">
          {mode === "review" ? "Feedback" : "Guidance (optional)"}
        </label>
        <textarea
          id="request-changes-comment"
          value={comment}
          onChange={(e) => setComment(e.target.value)}
          placeholder={
            mode === "review"
              ? qaMode
                ? "Optional — what must change. Left empty, the latest Jira comments are used."
                : "Describe what must change (min 5 characters)..."
              : "Optional guidance for the fresh attempt..."
          }
          rows={5}
          autoFocus
          className="input resize-y font-normal"
        />
        {mode === "full" && <p className="mt-2 text-xs font-medium text-red-700">This permanently deletes the current attempt.</p>}
      </div>

      <DialogActions>
        <button type="button" onClick={onClose} className={CANCEL}>
          Cancel
        </button>
        <button
          type="button"
          disabled={!canSubmit || isPending}
          onClick={submit}
          className={cn(SUBMIT, mode === "review" ? "bg-amber-600 hover:bg-amber-700 dark:hover:bg-amber-500" : "bg-red-600 hover:bg-red-700 dark:hover:bg-red-500")}
        >
          {mode === "review" ? <RefreshCw className="h-4 w-4" aria-hidden="true" /> : <AlertTriangle className="h-4 w-4" aria-hidden="true" />}
          {isPending ? "Submitting..." : mode === "review" ? (qaMode ? "Apply to PR" : "Re-run with feedback") : "Full rework"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}

/** Duplicate of…: this task's issues move to the other task and this one is deleted — only while nothing has run. */
export function DuplicateOfDialog({
  pending,
  error,
  onClose,
  onSubmit,
  returnFocus,
}: {
  pending: boolean;
  error: string | null;
  onClose: () => void;
  onSubmit: (key: string) => void;
  returnFocus?: HTMLElement | null;
}) {
  const [key, setKey] = useState("");
  return (
    <ResponsiveDialog title="Duplicate of…" description="This task's issues move to that task, and this task is deleted." onClose={onClose} returnFocus={returnFocus}>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          if (key.trim()) onSubmit(key.trim());
        }}
        className="flex flex-col gap-4"
      >
        <div>
          <label htmlFor="duplicate-of-key" className="mb-1 block text-sm font-medium text-fg-2">
            The task that already does the work
          </label>
          <input id="duplicate-of-key" value={key} onChange={(e) => setKey(e.target.value)} placeholder="Task key" autoFocus className="input" />
          {error && <p className="mt-1 text-sm text-red-700">{error}</p>}
        </div>
        <DialogActions>
          <button type="button" onClick={onClose} className={CANCEL}>
            Cancel
          </button>
          <button type="submit" disabled={pending || !key.trim()} className={cn(SUBMIT, "bg-blue-600 hover:bg-blue-700 dark:hover:bg-blue-500")}>
            {pending ? "Folding…" : "Fold into it"}
          </button>
        </DialogActions>
      </form>
    </ResponsiveDialog>
  );
}

/**
 * Asks before a merge from Cruise: "Merge api #1255 into main (squash)?" — one pull request, or every ready one (Merge all),
 * with the ones left out and why. Says so when the branch goes afterwards: QA deploys from the task's branches.
 */
export function MergePullRequestsDialog({
  task: t,
  repo,
  baseBranch,
  isPending,
  onClose,
  onConfirm,
  returnFocus,
}: {
  task: DeliveryTask;
  /** One repository's pull request; null for Merge all. */
  repo: string | null;
  baseBranch: string | null;
  isPending: boolean;
  onClose: () => void;
  onConfirm: () => void;
  returnFocus?: HTMLElement | null;
}) {
  const open = t.repoTargets.filter((rt) => rt.prUrl && rt.prState !== "MERGED" && rt.prState !== "CLOSED");
  const chosen = repo ? open.filter((rt) => rt.repo === repo) : open.filter((rt) => !rt.mergeRefusal);
  const left = repo ? [] : open.filter((rt) => rt.mergeRefusal);
  const name = (rt: RepoTargetInfo) => `${rt.repo} ${prLabel(rt.prUrl ?? "").replace(/^PR /, "")}`;
  const into = baseBranch ?? "its base branch";
  const how = mergeMethodName(t.mergeMethod);
  const title = chosen.length === 1 ? `Merge ${name(chosen[0])} into ${into} (${how})?` : `Merge ${chosen.length} pull requests into ${into} (${how})?`;
  return (
    <ResponsiveDialog title={title} onClose={onClose} width={512} returnFocus={returnFocus}>
      <div className="space-y-2 text-sm text-fg-2">
        {chosen.length > 1 && (
          <ul className="list-disc space-y-0.5 pl-5">
            {chosen.map((rt) => (
              <li key={rt.repo} className="font-mono text-[13px]">
                {name(rt)}
              </li>
            ))}
          </ul>
        )}
        <p>The merge runs on GitHub under your own GitHub token for this project. The task stays in {t.phase === "REVIEW" ? "Review" : "its phase"}: nothing moves it.</p>
        {t.mergeDeletesBranch && (
          <p className="rounded-lg border border-amber-200 bg-amber-50 p-2.5 text-xs text-amber-800">
            {chosen.length === 1 ? `Its branch ${chosen[0].branch} is` : "Each branch is"} deleted on GitHub afterwards, as the project&apos;s settings say. QA deploys from the task&apos;s branches: a branch deleted before QA is over can break
            the test environment.
          </p>
        )}
        {left.length > 0 && (
          <div>
            <p className="font-medium text-fg">Left as they are:</p>
            <ul className="mt-1 space-y-0.5 text-xs">
              {left.map((rt) => (
                <li key={rt.repo}>{rt.mergeRefusal}</li>
              ))}
            </ul>
          </div>
        )}
      </div>
      <DialogActions>
        <button type="button" onClick={onClose} className={CANCEL}>
          Cancel
        </button>
        <button
          type="button"
          disabled={isPending || chosen.length === 0}
          onClick={onConfirm}
          className={cn(SUBMIT, "bg-green-600 hover:bg-green-700 dark:hover:bg-green-500")}
        >
          <GitMerge className="h-4 w-4" aria-hidden="true" />
          {isPending ? "Merging…" : "Merge"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}

/**
 * Close as done: the task goes to Done now, from its phase. Says what else happens — a running session is stopped — and asks
 * what to do with the Jira issue (a Jira task) and the open pull requests (when there are any), and why: the reason is
 * required, and goes to the Log and the audit with the closer's name.
 */
export function CloseAsDoneDialog({
  task: t,
  phaseLabel,
  isPending,
  error,
  onClose,
  onSubmit,
  returnFocus,
}: {
  task: DeliveryTask;
  /** "Implement · running": the phase and what it is doing, as the header's pill says it. */
  phaseLabel: string;
  isPending: boolean;
  error: string | null;
  onClose: () => void;
  onSubmit: (body: { moveJira: boolean; closePullRequests: boolean; reason: string }) => void;
  returnFocus?: HTMLElement | null;
}) {
  const inJira = t.tracker === "JIRA";
  const openPrs = t.repoTargets.filter((rt) => rt.prUrl && rt.prState !== "MERGED" && rt.prState !== "CLOSED");
  const running = t.phaseStatus === "RUNNING";
  const [moveJira, setMoveJira] = useState(inJira);
  const [closePrs, setClosePrs] = useState(false);
  const [reason, setReason] = useState("");
  const one = openPrs.length === 1;
  const prs = openPrs.map((rt) => `${rt.repo} ${prLabel(rt.prUrl ?? "").replace(/^PR /, "")}`).join(", ");
  return (
    <ResponsiveDialog
      title={`Close ${t.issueKey} as done?`}
      description={`The task goes to Done now, from ${phaseLabel}. Nothing runs on it afterwards; from Done, Request changes can still start it over with a Full rework.`}
      onClose={onClose}
      width={560}
      returnFocus={returnFocus}
    >
      <form
        onSubmit={(e) => {
          e.preventDefault();
          if (reason.trim()) onSubmit({ moveJira: inJira && moveJira, closePullRequests: openPrs.length > 0 && closePrs, reason: reason.trim() });
        }}
        className="flex flex-col gap-3"
      >
        {running && (
          <p className="rounded-lg border border-amber-200 bg-amber-50 p-2.5 text-sm text-amber-800">What runs on the task now is stopped first, as Stop stops it.</p>
        )}
        {inJira && (
          <label htmlFor="close-move-jira" className="flex items-start gap-2.5 text-sm">
            <input id="close-move-jira" type="checkbox" checked={moveJira} onChange={(e) => setMoveJira(e.target.checked)} className="mt-0.5" />
            <span>
              Move the Jira issue to Done <span className="text-muted">— the status the project&apos;s Jira status map names for Done</span>
            </span>
          </label>
        )}
        {openPrs.length > 0 && (
          <fieldset className="flex flex-col gap-2">
            <legend className="mb-1 text-sm font-semibold text-fg">
              {one ? "Its pull request" : "Its pull requests"} ({prs}, open)
            </legend>
            <label htmlFor="close-prs-leave" className="flex items-center gap-2.5 text-sm">
              <input id="close-prs-leave" type="radio" name="close-prs" checked={!closePrs} onChange={() => setClosePrs(false)} />
              Leave {one ? "it" : "them"} open
            </label>
            <label htmlFor="close-prs-close" className="flex items-center gap-2.5 text-sm">
              <input id="close-prs-close" type="radio" name="close-prs" checked={closePrs} onChange={() => setClosePrs(true)} />
              Close {one ? "it" : "them"} on GitHub and delete {one ? "its branch" : "their branches"}
            </label>
          </fieldset>
        )}
        <div>
          <label htmlFor="close-reason" className="mb-1 block text-sm font-semibold text-fg">
            Why
          </label>
          <textarea
            id="close-reason"
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            rows={3}
            maxLength={2000}
            autoFocus
            placeholder="Done by hand in the api repository; the agent's work is not needed."
            className="input resize-y font-normal"
          />
          <p className="mt-1 text-xs text-muted">Written to the task&apos;s Log and to the audit, with your name.</p>
          {error && <p className="mt-1 whitespace-pre-line text-sm text-red-700">{error}</p>}
        </div>
        <DialogActions>
          <button type="button" onClick={onClose} className={CANCEL}>
            Cancel
          </button>
          <button type="submit" disabled={isPending || !reason.trim()} className={cn(SUBMIT, "bg-green-600 hover:bg-green-700 dark:hover:bg-green-500")}>
            <CheckCircle2 className="h-4 w-4" aria-hidden="true" />
            {isPending ? "Closing…" : "Close as done"}
          </button>
        </DialogActions>
      </form>
    </ResponsiveDialog>
  );
}
