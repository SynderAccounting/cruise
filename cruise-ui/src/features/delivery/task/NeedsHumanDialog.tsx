import { useState } from "react";
import type { DeliveryTask } from "../api";
import { useNeedsHumanDecision } from "../hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";

export type NeedsHumanDecision = "continue" | "take-over";

const COPY: Record<NeedsHumanDecision, { title: string; body: string; label: string; placeholder: string; confirm: string; pending: string }> = {
  continue: {
    title: "Continue with Cruise",
    body: "Cruise goes on as if nothing had stopped it: the autopilot moves on, and in Review the next round of comments goes out at the next look at the pull requests. A pull request at its round limit gets as many rounds again; one that grew counts from the files it has now.",
    label: "Note for the agent (optional)",
    placeholder: "What the agent should keep in mind from here",
    confirm: "Continue with Cruise",
    pending: "Going on…",
  },
  "take-over": {
    title: "Take over the task",
    body: "The task is closed in Cruise and whatever runs on it stops. Its pull requests, its Jira issue and its labels stay as they are, for you to carry on by hand.",
    label: "Why (optional)",
    placeholder: "What you take it over for",
    confirm: "Take over",
    pending: "Taking over…",
  },
};

/** Asks for the note of a decision on a task Cruise stopped for a person, and sends it. */
export function NeedsHumanDialog({ task, decision, onClose }: { task: DeliveryTask; decision: NeedsHumanDecision; onClose: () => void }) {
  const decide = useNeedsHumanDecision();
  const [comment, setComment] = useState("");
  const [error, setError] = useState<string | null>(null);
  const copy = COPY[decision];

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    setError(null);
    decide.mutate(
      { id: task.id, decision, comment: comment.trim() },
      { onSuccess: onClose, onError: (err) => setError(apiErrorMessage(err, `Could not ${decision === "continue" ? "let Cruise go on" : "take the task over"}.`)) },
    );
  };

  return (
    <ResponsiveDialog title={`${copy.title} — ${task.issueKey}`} onClose={onClose} alert={decision === "take-over"} holdOpen={decide.isPending ? copy.pending : null}>
      <form onSubmit={submit} className="space-y-4">
        <p className="text-sm text-fg-2">{copy.body}</p>
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-fg">{copy.label}</span>
          <textarea
            id={`needs-human-${decision}-comment`}
            value={comment}
            onChange={(e) => setComment(e.target.value)}
            maxLength={2000}
            rows={3}
            placeholder={copy.placeholder}
            className="input min-h-[5rem]"
          />
        </label>
        {error && (
          <p role="alert" className="whitespace-pre-line text-sm text-danger">
            {error}
          </p>
        )}
        <DialogActions>
          <button type="button" onClick={onClose} disabled={decide.isPending} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
            Cancel
          </button>
          <button
            type="submit"
            disabled={decide.isPending}
            className={
              decision === "take-over"
                ? "rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
                : "rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
            }
          >
            {decide.isPending ? copy.pending : copy.confirm}
          </button>
        </DialogActions>
      </form>
    </ResponsiveDialog>
  );
}
