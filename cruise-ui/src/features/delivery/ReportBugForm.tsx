import { useState, type FormEvent } from "react";
import { Bug } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import { useReportBug } from "./hooks";

/**
 * Report bug, on the Bugs tab of a task made in Cruise while it is in QA: what a QA person files as a
 * Jira bug sub-issue for a Jira task. The bug gets the project's next key, and the bug-fix flow fixes it as it fixes Jira's.
 */
export function ReportBugForm({ taskId, refusal }: { taskId: string; refusal: string | null }) {
  const report = useReportBug(taskId);
  const [open, setOpen] = useState(false);
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    try {
      await report.mutateAsync({ title: title.trim(), description: description.trim() || undefined });
      setTitle("");
      setDescription("");
      setOpen(false);
    } catch (err) {
      setError(apiErrorMessage(err, "Could not file the bug."));
    }
  };

  if (!open || refusal) {
    return (
      <div className="flex justify-end border-b border-gray-100 px-4 py-2">
        <Refusal reason={refusal} side="left">
          {(refused) => (
            <button
              type="button"
              {...refused}
              onClick={() => !refusal && setOpen(true)}
              className={cn(
                "inline-flex items-center gap-1.5 rounded-md border border-gray-300 bg-surface px-2.5 py-1 text-xs font-medium",
                refusal ? "cursor-not-allowed text-gray-400" : "text-gray-700 hover:bg-gray-50",
              )}
            >
              <Bug className="h-3.5 w-3.5" aria-hidden="true" />
              Report bug
            </button>
          )}
        </Refusal>
      </div>
    );
  }
  return (
    <form onSubmit={submit} className="space-y-3 border-b border-gray-100 p-4">
      {error && <p className="text-sm text-red-700">{error}</p>}
      <div>
        <label htmlFor="report-bug-title" className="mb-1 block text-sm font-medium text-gray-700">
          Bug
        </label>
        <input id="report-bug-title" value={title} onChange={(e) => setTitle(e.target.value)} required maxLength={500} placeholder="What goes wrong" className="input" />
      </div>
      <div>
        <label htmlFor="report-bug-description" className="mb-1 block text-sm font-medium text-gray-700">
          Steps, expected and actual
        </label>
        <textarea
          id="report-bug-description"
          value={description}
          onChange={(e) => setDescription(e.target.value)}
          rows={5}
          maxLength={50_000}
          placeholder={"Steps to reproduce\n1. …\n\nExpected: …\nActual: …"}
          className="input resize-y"
        />
      </div>
      <div className="flex justify-end gap-2">
        <button type="button" onClick={() => setOpen(false)} disabled={report.isPending} className="rounded-lg bg-gray-100 px-3 py-1.5 text-sm font-medium text-gray-700 hover:bg-gray-200">
          Cancel
        </button>
        <button type="submit" disabled={report.isPending || !title.trim()} className="rounded-lg bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50">
          {report.isPending ? "Filing…" : "File bug"}
        </button>
      </div>
    </form>
  );
}
