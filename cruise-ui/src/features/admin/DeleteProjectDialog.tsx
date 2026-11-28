import { useState } from "react";
import type { ProjectDeletionPreview, ProjectDeletionResult } from "./api";
import { useProjectDeletionPreview, useDeleteProject } from "./hooks";
import { DialogActions } from "@/shared/ui/ResponsiveDialog";
import { Dialog } from "./Dialog";
import { apiErrorMessage } from "@/shared/api/errorMessage";

/** The result block's second sentence (the r9-contract-fix addendum): the folder and S3 documents are removed in the
 *  background, never on the request — listing the S3 keys can fail, and a project with none answers [documentsQueued]
 *  null rather than 0. */
function cleanupMessage(result: ProjectDeletionResult): string {
  if (result.documentsProblem) return `Its folder is being removed in the background. ${result.documentsProblem}`;
  if (!result.documentsQueued) return "Its folder is being removed in the background — no documents in S3.";
  return `Its folder and ${result.documentsQueued} document${result.documentsQueued === 1 ? "" : "s"} in S3 are being removed in the background — see Platform audit for the result.`;
}

const COUNT_LABELS: { key: keyof ProjectDeletionPreview["counts"]; label: string }[] = [
  { key: "tasks", label: "tasks" },
  { key: "bugFixes", label: "bug fixes" },
  { key: "repositories", label: "repositories" },
  { key: "agents", label: "agents" },
  { key: "chats", label: "chats" },
  { key: "snapshots", label: "snapshots" },
];

/**
 * Project Delete: a hard delete of an archived project, confirmed by typing its key — no undo in the
 * portal. It also deletes the project's documents in S3, alongside the
 * database cascade and its directory; GitHub and Jira are left alone.
 */
export function DeleteProjectDialog({
  orgId,
  projectId,
  projectName,
  onClose,
  onDeleted,
}: {
  orgId: string;
  projectId: string;
  projectName: string;
  onClose: () => void;
  onDeleted: () => void;
}) {
  const { data: preview, error: previewError } = useProjectDeletionPreview(orgId, projectId);
  const del = useDeleteProject(orgId);
  const [confirm, setConfirm] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<ProjectDeletionResult | null>(null);

  const blocked = (preview?.blockers.length ?? 0) > 0;
  const matches = !!preview && confirm === preview.key;

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    if (!preview || !matches) return;
    setError(null);
    del.mutate(
      { projectId, confirm },
      {
        onSuccess: setResult,
        onError: (err) => setError(apiErrorMessage(err, `Could not delete ${projectName}.`)),
      },
    );
  };

  if (result) {
    return (
      <Dialog title={`${result.name} is deleted.`} onClose={onDeleted}>
        <p className="text-sm text-gray-700">{cleanupMessage(result)}</p>
        <DialogActions>
          <button
            type="button"
            onClick={onDeleted}
            className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200"
          >
            Close
          </button>
        </DialogActions>
      </Dialog>
    );
  }

  return (
    <Dialog title={`Delete ${projectName}?`} onClose={onClose}>
      {!preview && !previewError && <p className="text-sm text-gray-500">Checking what would go…</p>}
      {previewError && <p className="text-sm text-red-700">{apiErrorMessage(previewError, "Could not check this project.")}</p>}
      {preview && (
        <form onSubmit={submit} className="space-y-4">
          <p className="text-sm text-gray-700">
            Deletes {projectName} and its tasks, bug fixes, repositories, agents, chats and settings for good —
            including its documents in S3. GitHub branches and Jira stay untouched. This can't be undone.
          </p>
          <dl className="grid grid-cols-3 gap-x-4 gap-y-1 rounded-lg bg-gray-50 px-4 py-3 text-sm">
            {COUNT_LABELS.map(({ key, label }) => (
              <div key={key} className="contents">
                <dt className="text-gray-500">{label}</dt>
                <dd className="col-span-2 font-medium text-gray-900">{preview.counts[key]}</dd>
              </div>
            ))}
          </dl>
          {preview.directory && <p className="text-xs text-gray-500">Its directory ({preview.directory}) is removed too.</p>}
          {blocked && (
            <div className="space-y-1 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-800">
              {preview.blockers.map((b) => (
                <p key={b.code}>{b.message}</p>
              ))}
            </div>
          )}
          <label className="block">
            <span className="mb-1 block text-sm font-medium text-gray-700">
              Type <span className="font-mono">{preview.key}</span> to confirm
            </span>
            <input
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
            <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
              Cancel
            </button>
            <button
              type="submit"
              disabled={del.isPending || blocked || !matches}
              className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
            >
              {del.isPending ? "Deleting…" : "Delete"}
            </button>
          </DialogActions>
        </form>
      )}
    </Dialog>
  );
}
