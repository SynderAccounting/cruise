import { useState } from "react";
import type { JiraHandoverForm } from "./api";
import { useHandoverByHand, useHandoverForm } from "./hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";

/**
 * Fill in by hand, after a QA hand-over failed: the fields the hand-over writes, prefilled with what the failed attempt
 * made — or each field's empty shape — for a person to correct and send. Saving writes them to the Jira issue as they are
 * and moves the task on as that person's approval would; Jira refusing them leaves the form open with Jira's words.
 * A task that skips QA hands over to the release: its Notes for QA is fixed and shown read-only.
 */
export function HandoverByHandModal({ taskId, issueKey, onClose, returnFocus }: {
  taskId: string;
  issueKey: string;
  onClose: () => void;
  returnFocus?: HTMLElement | null;
}) {
  const form = useHandoverForm(taskId, true);
  return (
    <ResponsiveDialog
      title={
        <>
          {form.data?.qaSkipped ? "Release" : "QA"} hand-over by hand —{" "}
          <span className="font-mono text-blue-700">{form.data?.issueKey ?? issueKey}</span>
        </>
      }
      onClose={onClose}
      width={672}
      returnFocus={returnFocus}
    >
      {form.isLoading && <p className="text-sm text-muted">Loading…</p>}
      {form.isError && (
        <p className="rounded border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">{apiErrorMessage(form.error, "Could not open the hand-over fields.")}</p>
      )}
      {form.data && <HandoverFields taskId={taskId} form={form.data} onClose={onClose} />}
    </ResponsiveDialog>
  );
}

/** The form itself, mounted once the fields have loaded so each text starts from what the server answered. */
function HandoverFields({ taskId, form, onClose }: {
  taskId: string;
  form: JiraHandoverForm;
  onClose: () => void;
}) {
  const { fields } = form;
  const save = useHandoverByHand();
  const [texts, setTexts] = useState<Record<string, string>>(() => Object.fromEntries(fields.map((f) => [f.field, f.text])));

  const submit = () =>
    save.mutate(
      { id: taskId, body: { qaNotes: texts.QA_NOTES, migrationConfig: texts.MIGRATION_CONFIG } },
      { onSuccess: onClose },
    );

  return (
    <>
      <p className="text-sm text-fg-2">
        {form.qaSkipped
          ? "This task skips QA. Written to the Jira issue exactly as below, and the task then closes as your approval would close it. Migration config left empty says None."
          : "Written to the Jira issue exactly as below, and the task then moves on as your approval would move it. A field left empty says there is nothing to add."}
      </p>
      <div className="space-y-4 pt-1">
        {fields.map((f) => (
          <label key={f.field} className="block">
            <span className="text-sm font-medium text-gray-800">{f.label}</span>{" "}
            <span className="font-mono text-[11px] text-gray-400">{f.jiraField}</span>
            <textarea
              value={texts[f.field] ?? ""}
              onChange={(e) => setTexts((prev) => ({ ...prev, [f.field]: e.target.value }))}
              readOnly={f.readOnly}
              rows={f.readOnly ? 1 : f.field === "QA_NOTES" ? 9 : 4}
              className={`mt-1 w-full rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-800 focus:border-blue-500 focus:outline-none focus:ring-1 focus:ring-blue-500 ${f.readOnly ? "bg-sunken" : ""}`}
            />
          </label>
        ))}
      </div>
      {save.isError && (
        <p className="rounded border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {apiErrorMessage(save.error, "Jira did not take the fields.")}
        </p>
      )}
      <DialogActions>
        <button type="button" onClick={onClose} className="rounded-lg border border-border-strong bg-surface px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
          Cancel
        </button>
        <button
          type="button"
          onClick={submit}
          disabled={save.isPending}
          className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-semibold text-white hover:bg-blue-700 disabled:opacity-50 dark:hover:bg-blue-500"
        >
          {save.isPending ? "Writing…" : "Write to Jira and move on"}
        </button>
      </DialogActions>
    </>
  );
}
