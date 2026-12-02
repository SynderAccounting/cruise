import { useState } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { useRemoveSkillCollection } from "../hooks";
import { usesLost } from "../library";
import type { SkillCollection } from "../types";

const CANCEL = "rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200";

/**
 * Remove a collection? It says what stops using its skills — each project's phases that map one — before it goes; a
 * refusal is shown in place, as the server words it.
 */
export function RemoveCollectionDialog({
  collection,
  returnFocus,
  onClose,
}: {
  collection: SkillCollection;
  returnFocus: HTMLElement | null;
  onClose: () => void;
}) {
  const remove = useRemoveSkillCollection();
  const [error, setError] = useState<string | null>(null);
  const lost = usesLost(collection);
  const count = collection.skills.length;
  const run = () => {
    if (remove.isPending) return;
    setError(null);
    remove.mutate(collection.id, {
      onSuccess: () => {
        onClose();
        useToast.getState().add({ type: "success", title: "Skills removed", message: `${collection.name} is no longer in the library.` });
      },
      onError: (e) => setError(apiErrorMessage(e, `${collection.name} was not removed.`)),
    });
  };
  return (
    <ResponsiveDialog
      alert
      title={`Remove ${collection.name}?`}
      description={`${count === 1 ? "Its skill leaves" : `Its ${count} skills leave`} the library and every project's phases; a phase that starts after this runs without ${count === 1 ? "it" : "them"}.`}
      returnFocus={returnFocus}
      onClose={onClose}
    >
      {lost.length === 0 ? (
        <p className="text-sm text-gray-700">No project's phase uses its skills.</p>
      ) : (
        <div className="text-sm text-gray-700">
          <p>These stop using its skills:</p>
          <ul className="mt-2 list-disc space-y-1 pl-5">
            {lost.map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
        </div>
      )}
      {error && (
        <p role="alert" className="whitespace-pre-line text-sm text-red-700">
          {error}
        </p>
      )}
      <DialogActions>
        <button type="button" onClick={onClose} className={CANCEL}>
          Cancel
        </button>
        <button
          type="button"
          onClick={run}
          disabled={remove.isPending}
          className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
        >
          {remove.isPending ? "Removing…" : "Remove"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}
