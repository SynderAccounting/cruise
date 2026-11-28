import { useState } from "react";
import { cn } from "@/shared/ui/utils";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";

/** Delete a task — from the list or its page: type the key to confirm, and choose whether its branches, PRs and files go too. */
export function DeleteTaskModal({
  issueKey,
  isPending,
  onClose,
  onConfirm,
  returnFocus,
}: {
  issueKey: string;
  isPending: boolean;
  onClose: () => void;
  onConfirm: (cascade: boolean) => void;
  returnFocus?: HTMLElement | null;
}) {
  const [typedKey, setTypedKey] = useState("");
  const [cascade, setCascade] = useState(false);
  const canConfirm = typedKey.trim().toUpperCase() === issueKey.toUpperCase();
  return (
    <ResponsiveDialog
      title={
        <>
          Delete <span className="font-mono">{issueKey}</span>?
        </>
      }
      description="This removes the task from the portal. The Jira ticket stays untouched."
      onClose={onClose}
      alert
      returnFocus={returnFocus}
    >
      <label className="flex cursor-pointer items-start gap-2 rounded-lg border border-amber-200 bg-amber-50 p-3">
        <input type="checkbox" checked={cascade} onChange={(e) => setCascade(e.target.checked)} className="mt-0.5 rounded border-gray-300" />
        <div className="text-sm">
          <p className="font-medium text-amber-900">Also delete branches, PRs, and local files</p>
          <p className="mt-0.5 text-xs text-amber-800">
            Stops the Claude session (if running), closes the GitHub PRs and deletes the remote + local branches — including QA bug-fix PRs and branches — and
            removes the worktrees and the local <code className="rounded bg-amber-100 px-1">docs/{issueKey}/</code> directory. A task re-created for this issue
            starts from a clean base. Does not touch the Jira ticket.
          </p>
        </div>
      </label>
      <div>
        <label htmlFor="delete-task-key" className="mb-1 block text-sm font-medium text-fg-2">
          Type <span className="font-mono">{issueKey}</span> to confirm
        </label>
        <input
          id="delete-task-key"
          type="text"
          value={typedKey}
          onChange={(e) => setTypedKey(e.target.value.toUpperCase())}
          placeholder={issueKey}
          className="input font-mono"
          autoFocus
        />
      </div>
      <DialogActions>
        <button type="button" onClick={onClose} className="rounded-lg border border-border-strong bg-surface px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
          Cancel
        </button>
        <button
          type="button"
          disabled={!canConfirm || isPending}
          onClick={() => onConfirm(cascade)}
          className={cn("rounded-lg px-4 py-2 text-sm font-semibold text-white disabled:opacity-50", "bg-red-700 hover:bg-red-800 dark:bg-red-600 dark:hover:bg-red-500")}
        >
          {isPending ? "Deleting..." : cascade ? "Delete cascade" : "Delete"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}
