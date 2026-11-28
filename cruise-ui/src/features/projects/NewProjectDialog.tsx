import { useState, type ReactNode } from "react";
import { useNavigate } from "react-router-dom";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { projectPath } from "@/shared/routes";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { cn } from "@/shared/ui/utils";
import { useCreateProject } from "./hooks";
import { EMPTY_PROJECT_DRAFT, draftKey, draftReady, keyProblem, type NewProjectDraft } from "./projects";

/**
 * A new project's Name and Key: the key is filled from the name as it is typed — lower case, spaces as hyphens, other
 * characters dropped — until the person edits it, and shows the address it makes. It never changes once the project is
 * made. The fields of the New project dialog, and of the new-organization wizard (its step 2, which words the
 * address's note its own way with [note]).
 */
export function NewProjectFields({
  draft,
  onChange,
  note,
}: {
  draft: NewProjectDraft;
  onChange: (draft: NewProjectDraft) => void;
  note?: (address: string) => ReactNode;
}) {
  const orgSlug = useOrgSlug();
  const key = draftKey(draft);
  const problem = key ? keyProblem(key) : null;
  // Shown as typed: a key the rules take needs no escaping, and the placeholder must not show escaped. In the new
  // organization's wizard there is no organization yet: its part of the address is left open.
  const address = orgSlug ? decodeURIComponent(projectPath(orgSlug, key || "…")) : `/o/…/p/${key || "…"}`;
  return (
    <div className="space-y-4">
      <label className="block">
        <span className="mb-1 block text-sm font-medium text-gray-700">Name</span>
        <input
          type="text"
          required
          maxLength={200}
          autoFocus
          autoComplete="off"
          value={draft.name}
          onChange={(e) => onChange({ ...draft, name: e.target.value })}
          className="input h-11 tablet:h-10"
        />
      </label>
      <label className="block">
        <span className="mb-1 block text-sm font-medium text-gray-700">Key</span>
        <input
          type="text"
          required
          maxLength={40}
          autoComplete="off"
          spellCheck={false}
          value={key}
          aria-invalid={problem !== null}
          aria-describedby="new-project-key-help"
          onChange={(e) => onChange({ ...draft, key: e.target.value, keyEdited: true })}
          className="input h-11 font-mono tablet:h-10"
        />
        <span id="new-project-key-help" className={cn("mt-1 block text-xs", problem ? "text-red-700" : "text-gray-600")}>
          {problem ??
            (note ? (
              note(address)
            ) : (
              <>
                Its address: <span className="font-mono">{address}</span>. Can't be changed later.
              </>
            ))}
        </span>
      </label>
    </div>
  );
}

/**
 * New project (Projects-A, and the switcher's "New project"): a name and a key, in a dialog (a sheet on a phone). Made,
 * the project opens on its settings, with what to set first — the manager reaches it at once; anyone else gets access in
 * Members.
 */
export function NewProjectDialog({ onClose }: { onClose: () => void }) {
  const orgSlug = useOrgSlug();
  const navigate = useNavigate();
  const create = useCreateProject();
  const [draft, setDraft] = useState<NewProjectDraft>(EMPTY_PROJECT_DRAFT);
  const [error, setError] = useState<string | null>(null);

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    if (!draftReady(draft)) return;
    setError(null);
    create.mutate(
      { name: draft.name.trim(), key: draftKey(draft) },
      {
        onSuccess: (project) => {
          onClose();
          navigate(projectPath(orgSlug, project.key, "settings"), { state: { newProject: true } });
        },
        onError: (err) => setError(apiErrorMessage(err, "Could not create the project.")),
      },
    );
  };

  return (
    <ResponsiveDialog title="New project" onClose={onClose}>
      <form onSubmit={submit} className="space-y-4">
        <NewProjectFields draft={draft} onChange={setDraft} />
        {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
        <DialogActions>
          <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
            Cancel
          </button>
          <button
            type="submit"
            disabled={create.isPending || !draftReady(draft)}
            className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
          >
            {create.isPending ? "Creating…" : "Create project"}
          </button>
        </DialogActions>
      </form>
    </ResponsiveDialog>
  );
}
