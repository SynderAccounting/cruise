import type { RepoTargetInfo } from "./api";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";

/**
 * Asks before the portal merges the base branch into one repository's conflicting pull request. It says the two things
 * a person must know first: the base wins every conflict, and the merge commit lands on the pull request — which can
 * cost it its approvals.
 */
export function MergeConflictsModal({ target, baseBranch, onClose, onConfirm, isPending, returnFocus }: {
  target: RepoTargetInfo;
  baseBranch: string;
  onClose: () => void;
  onConfirm: () => void;
  isPending: boolean;
  returnFocus?: HTMLElement | null;
}) {
  const prLabel = target.prUrl ? target.prUrl.replace(/.*\/pull\//, "PR #") : "the pull request";
  return (
    <ResponsiveDialog
      title={
        <>
          Resolve conflicts — <span className="font-mono text-blue-700">{target.repo}</span>
        </>
      }
      onClose={onClose}
      width={512}
      returnFocus={returnFocus}
    >
      <div className="space-y-2 text-sm text-fg-2">
        <p>
          An agent session merges <span className="font-mono">{baseBranch}</span> into <span className="font-mono">{target.branch}</span>.
        </p>
        <p>
          In every conflict <span className="font-mono">{baseBranch}</span> wins; the task&apos;s change is carried over on top only where it still fits. The
          session&apos;s log lists what it had to drop.
        </p>
        <p>The merge commit is pushed to {prLabel}. If the repository dismisses approvals on new commits, they have to be given again.</p>
      </div>
      <DialogActions>
        <button type="button" onClick={onClose} className="rounded-lg border border-border-strong bg-surface px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
          Cancel
        </button>
        <button
          type="button"
          onClick={onConfirm}
          disabled={isPending}
          className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-semibold text-white hover:bg-blue-700 disabled:opacity-50 dark:hover:bg-blue-500"
        >
          Merge
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}
