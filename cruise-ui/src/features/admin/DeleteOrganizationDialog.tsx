import { useState } from "react";
import type { OrganizationDeletionResult } from "./deletionApi";
import { useDeleteOrganization, useOrganizationDeletionPreview } from "./deletionHooks";
import { DialogActions } from "@/shared/ui/ResponsiveDialog";
import { Dialog } from "./Dialog";
import { DeleteDocumentsCheckbox, NOT_TOUCHED } from "./DeleteDocumentsCheckbox";
import { cleanupMessage } from "./deletionText";
import { apiErrorMessage } from "@/shared/api/errorMessage";

const secondary = "rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200";

/** "1 task", "3 tasks". */
function count(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`;
}

/** "2 projects and 3 memberships": what goes with the organization, as the preview counts it. */
function holdings(projects: number, members: number): string {
  const p = count(projects, "project", "projects");
  return members === 0 ? p : `${p} and ${count(members, "membership", "memberships")}`;
}

/** What became of each project once the organization went: one line per project, as its own delete says it. */
function ResultLines({ result }: { result: OrganizationDeletionResult }) {
  return (
    <ul className="space-y-1 text-sm text-gray-700">
      {result.projects.map((project) => (
        <li key={project.projectId}>
          <span className="font-medium text-gray-900">{project.name}</span> — {cleanupMessage(project)}
        </li>
      ))}
      <li>Its own folder (skills) is being removed in the background — see Platform audit for the result.</li>
    </ul>
  );
}

/**
 * Delete organization: a hard delete of a closed or suspended organization with all its projects, confirmed by typing its
 * slug — no undo. Each project goes as a project's Delete takes it (its rows, its folder, its documents in S3 unless the box
 * is unticked), then the organization's rows and its own folder. People's accounts stay; GitHub, Jira and Slack are left
 * alone. [onDeleted] runs once the result is read: the page then has nothing to show.
 */
export function DeleteOrganizationDialog({
  orgId,
  name,
  onClose,
  onDeleted,
}: {
  orgId: string;
  name: string;
  onClose: () => void;
  onDeleted: () => void;
}) {
  const { data: preview, error: previewError } = useOrganizationDeletionPreview(orgId);
  const del = useDeleteOrganization(orgId);
  const [confirm, setConfirm] = useState("");
  const [deleteDocuments, setDeleteDocuments] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<OrganizationDeletionResult | null>(null);

  const blocked = (preview?.blockers.length ?? 0) > 0;
  const matches = !!preview && confirm === preview.slug;

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    if (!preview || !matches) return;
    setError(null);
    del.mutate(
      { confirm, deleteDocuments: deleteDocuments || !preview.documentsInS3 },
      { onSuccess: setResult, onError: (err) => setError(apiErrorMessage(err, `Could not delete ${name}.`)) },
    );
  };

  if (result) {
    return (
      <Dialog title={`${result.name} is deleted.`} onClose={onDeleted}>
        <ResultLines result={result} />
        <DialogActions>
          <button type="button" onClick={onDeleted} className={secondary}>
            Close
          </button>
        </DialogActions>
      </Dialog>
    );
  }

  return (
    <Dialog title={`Delete ${name}?`} onClose={onClose}>
      {!preview && !previewError && <p className="text-sm text-gray-500">Checking what would go…</p>}
      {previewError && <p className="text-sm text-red-700">{apiErrorMessage(previewError, "Could not check this organization.")}</p>}
      {preview && (
        <form onSubmit={submit} className="space-y-4">
          <p className="text-sm text-gray-700">
            Deletes {name} for good with {holdings(preview.projects.length, preview.members)}: every project's tasks, repositories,
            agents, chats and settings, the organization's settings, invitations and skills. People's accounts stay. This can't be
            undone.
          </p>
          {preview.projects.length > 0 && (
            <ul className="divide-y divide-gray-100 rounded-lg bg-gray-50 px-4 py-1 text-sm">
              {preview.projects.map((project) => (
                <li key={project.projectId} className="flex flex-wrap justify-between gap-x-4 py-2">
                  <span className="font-medium text-gray-900">
                    {project.name} <span className="font-mono text-xs text-gray-500">{project.key}</span>
                  </span>
                  <span className="text-gray-600">
                    {count(project.counts.tasks, "task", "tasks")}, {count(project.counts.repositories, "repository", "repositories")}
                  </span>
                </li>
              ))}
            </ul>
          )}
          <p className="text-xs text-gray-500">
            Every project's folder on the server and the organization's own ({preview.directory}) are removed too. {NOT_TOUCHED}
          </p>
          {preview.documentsInS3 && <DeleteDocumentsCheckbox checked={deleteDocuments} onChange={setDeleteDocuments} disabled={blocked} />}
          {blocked && (
            <div className="space-y-1 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-800">
              {preview.blockers.map((b) => (
                <p key={b.code}>{b.message}</p>
              ))}
            </div>
          )}
          <label className="block">
            <span className="mb-1 block text-sm font-medium text-gray-700">
              Type <span className="font-mono">{preview.slug}</span> to confirm
            </span>
            <input
              id="delete-organization-confirm"
              value={confirm}
              onChange={(e) => setConfirm(e.target.value)}
              disabled={blocked}
              autoFocus
              autoComplete="off"
              spellCheck={false}
              className="input"
            />
          </label>
          {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
          <DialogActions>
            <button type="button" onClick={onClose} className={secondary}>
              Cancel
            </button>
            <button
              type="submit"
              disabled={del.isPending || blocked || !matches}
              className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
            >
              {del.isPending ? "Deleting…" : "Delete organization"}
            </button>
          </DialogActions>
        </form>
      )}
    </Dialog>
  );
}
