import { useState } from "react";
import { Pencil } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import type { DeliveryTask } from "./api";
import { useUpdateTaskDescription } from "./hooks";

/**
 * The text of a task made in Cruise on its card: what a Jira task's description is to its phases, kept in Cruise
 * and edited here. A phase reads it as it is when the phase starts.
 */
export function CruiseTaskText({ task }: { task: DeliveryTask }) {
  const update = useUpdateTaskDescription();
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState(task.description ?? "");
  const [error, setError] = useState<string | null>(null);

  const save = async () => {
    setError(null);
    try {
      await update.mutateAsync({ id: task.id, description: draft.trim() || null });
      setEditing(false);
    } catch (err) {
      setError(apiErrorMessage(err, "Could not save the description."));
    }
  };

  return (
    <section aria-labelledby="cruise-task-text" className="rounded-xl border border-border bg-surface p-4">
      <div className="mb-2 flex items-center justify-between gap-3">
        <h3 id="cruise-task-text" className="text-sm font-semibold text-gray-900">
          Description
        </h3>
        {!editing && (
          <Refusal reason={task.actionRefusal} side="left">
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => {
                  if (task.actionRefusal) return;
                  setDraft(task.description ?? "");
                  setEditing(true);
                }}
                className={cn(
                  "inline-flex items-center gap-1 rounded-md px-2 py-1 text-xs font-medium",
                  task.actionRefusal ? "cursor-not-allowed text-gray-400" : "text-gray-600 hover:bg-gray-100",
                )}
              >
                <Pencil className="h-3.5 w-3.5" aria-hidden="true" />
                Edit
              </button>
            )}
          </Refusal>
        )}
      </div>
      {editing ? (
        <div className="space-y-2">
          {error && <p className="text-sm text-red-700">{error}</p>}
          <textarea
            aria-label="Description"
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            rows={10}
            maxLength={50_000}
            className="input resize-y font-mono text-[13px]"
          />
          <p className="text-xs text-gray-500">A phase reads the text as it is when it starts; one running now keeps what it was given.</p>
          <div className="flex justify-end gap-2">
            <button type="button" onClick={() => setEditing(false)} disabled={update.isPending} className="rounded-lg bg-gray-100 px-3 py-1.5 text-sm font-medium text-gray-700 hover:bg-gray-200">
              Cancel
            </button>
            <button type="button" onClick={() => void save()} disabled={update.isPending} className="rounded-lg bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50">
              {update.isPending ? "Saving…" : "Save"}
            </button>
          </div>
        </div>
      ) : task.description ? (
        <pre className="whitespace-pre-wrap font-sans text-sm leading-relaxed text-gray-800">{task.description}</pre>
      ) : (
        <p className="text-sm text-gray-500">No description — the phases work from the title alone. Add the context they should know.</p>
      )}
    </section>
  );
}
