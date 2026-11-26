import { useState, type FormEvent } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import type { ProjectGithubToken } from "./api";
import { useSetGithubTokenForProjects } from "./hooks";
import { buttonClass, INPUT_CLASS, LABEL_CLASS, type TokenTests } from "./profileParts";

/**
 * One token for an organization's projects: a box per project — each saying whether it replaces a saved token — and one
 * token field. Saved for every project ticked, or — refused — for none; each is then tested, and its row says how it went.
 */
export function SaveForAllDialog({
  organizationName,
  projects,
  tests,
  onClose,
  onSaved,
}: {
  organizationName: string;
  projects: ProjectGithubToken[];
  tests: TokenTests;
  onClose: () => void;
  /** The projects the token was saved for: the page tests each. */
  onSaved: (projectIds: string[]) => void;
}) {
  const save = useSetGithubTokenForProjects();
  const addToast = useToast((s) => s.add);
  const [ticked, setTicked] = useState<string[]>(() => projects.map((project) => project.projectId));
  const [token, setToken] = useState("");
  const [error, setError] = useState<string | null>(null);
  const chosen = projects.filter((project) => ticked.includes(project.projectId)).map((project) => project.projectId);
  const saveLabel = chosen.length === 1 ? "Save for 1 project" : `Save for ${chosen.length} projects`;

  const toggle = (projectId: string) =>
    setTicked((current) => (current.includes(projectId) ? current.filter((id) => id !== projectId) : [...current, projectId]));

  const submit = (event: FormEvent) => {
    event.preventDefault();
    const typed = token.trim();
    if (!typed || chosen.length === 0) return;
    setError(null);
    save.mutate(
      { projectIds: chosen, githubToken: typed },
      {
        onSuccess: () => {
          addToast({
            type: "success",
            title: "Token saved",
            message: chosen.length === 1 ? "Saved for 1 project — testing it now." : `Saved for ${chosen.length} projects — testing each now.`,
          });
          onSaved(chosen);
        },
        onError: (err) => setError(apiErrorMessage(err, "Could not save the token — nothing was saved.")),
      },
    );
  };

  return (
    <ResponsiveDialog
      title={projects.length > 1 ? `One token for every ${organizationName} project` : `A token for ${projects[0]?.projectName ?? organizationName}`}
      description="Saves the same token for each project you tick. It is stored once per project, so you can replace one later without touching the rest."
      onClose={onClose}
      width={520}
    >
      <form onSubmit={submit} className="flex flex-col gap-4">
        <div role="group" aria-label="Projects" className="flex flex-col rounded-[10px] border border-border">
          {projects.map((project) => {
            const failed = tests[project.projectId]?.state === "failed";
            return (
              <label
                key={project.projectId}
                className="flex min-h-11 cursor-pointer flex-wrap items-center gap-x-3 gap-y-0.5 border-t border-border-soft px-3 py-2 first:border-t-0"
              >
                <input
                  type="checkbox"
                  checked={ticked.includes(project.projectId)}
                  onChange={() => toggle(project.projectId)}
                  className="h-[18px] w-[18px] shrink-0 accent-blue-600"
                />
                <b className="font-semibold text-fg">{project.projectName}</b>
                <small className="ml-auto text-right text-[13px] text-faint">
                  {project.hasGithubToken ? (failed ? "replaces the saved one · it failed its last test" : "replaces the saved one") : "no token yet"}
                </small>
              </label>
            );
          })}
        </div>
        <div className="flex flex-col gap-1.5">
          <label htmlFor="save-for-all-token" className={LABEL_CLASS}>
            GitHub token
          </label>
          <input
            id="save-for-all-token"
            type="password"
            autoFocus
            autoComplete="new-password"
            spellCheck={false}
            value={token}
            onChange={(e) => setToken(e.target.value)}
            placeholder="ghp_…"
            className={INPUT_CLASS}
          />
        </div>
        <p className="text-xs text-faint">After saving, the token is tested against each project's repositories; a project it can't reach says so in its row.</p>
        {error && (
          <p role="alert" className="whitespace-pre-line text-sm text-danger">
            {error}
          </p>
        )}
        <DialogActions>
          <button type="button" onClick={onClose} disabled={save.isPending} className={buttonClass("secondary")}>
            Cancel
          </button>
          <button type="submit" disabled={save.isPending || chosen.length === 0 || !token.trim()} className={buttonClass("primary")}>
            {save.isPending ? "Saving…" : saveLabel}
          </button>
        </DialogActions>
      </form>
    </ResponsiveDialog>
  );
}
