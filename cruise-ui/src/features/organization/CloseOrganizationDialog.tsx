import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { readMe } from "@/shared/api/me";
import { orgLeft } from "@/shared/api/projectAccess";
import { useToast } from "@/shared/hooks/useToast";
import { LEGACY_ROUTES } from "@/shared/routes";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { useCloseOrganization } from "./hooks";

/** "1 member", "3 projects". */
function count(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`;
}

/**
 * Close organization, confirmed by typing its name exactly: everyone goes from it at once — its managers too — its projects
 * are archived and a session still running stops. Final: nobody opens it again, and the Cruise admins may delete it with all
 * it holds. The page it was opened on is the closed organization's, so the person goes on to `/`: another organization of
 * theirs, or the welcome page.
 */
export function CloseOrganizationDialog({ organization, onClose }: { organization: { id: string; name: string }; onClose: () => void }) {
  const close = useCloseOrganization();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const addToast = useToast((s) => s.add);
  const [confirm, setConfirm] = useState("");
  const [error, setError] = useState<string | null>(null);
  const { id, name } = organization;
  const matches = confirm === name;

  const submit = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!matches) return;
    setError(null);
    let closed;
    try {
      closed = await close.mutateAsync({ organizationId: id, confirm });
    } catch (err) {
      setError(apiErrorMessage(err, `Could not close ${name}.`));
      return;
    }
    orgLeft(id);
    await readMe();
    // What was read in the closed organization is of no use any more.
    queryClient.removeQueries({ type: "inactive" });
    addToast({
      type: "success",
      title: `${closed.name} is closed`,
      message: `${count(closed.members, "member", "members")} left it and ${count(closed.archived, "project was", "projects were")} archived.`,
    });
    onClose();
    navigate(LEGACY_ROUTES.home, { replace: true });
  };

  return (
    <ResponsiveDialog title={`Close ${name}?`} onClose={onClose} alert>
      <form onSubmit={(event) => void submit(event)} className="space-y-4">
        <p className="text-sm text-fg-2">
          Everyone in {name} loses access at once — you and the other managers too — and its projects are archived; a session still
          running stops. Nobody can open it again, and the Cruise admins may delete it with all it holds. Your account stays, and so
          do your other organizations.
        </p>
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-fg">
            Type <span className="font-mono">{name}</span> to confirm
          </span>
          <input
            id="close-organization-confirm"
            value={confirm}
            onChange={(e) => setConfirm(e.target.value)}
            autoFocus
            autoComplete="off"
            spellCheck={false}
            className="input"
          />
        </label>
        {error && (
          <p role="alert" className="whitespace-pre-line text-sm text-danger">
            {error}
          </p>
        )}
        <DialogActions>
          <button
            type="button"
            onClick={onClose}
            disabled={close.isPending}
            className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200"
          >
            Cancel
          </button>
          <button
            type="submit"
            disabled={close.isPending || !matches}
            className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
          >
            {close.isPending ? "Closing…" : "Close organization"}
          </button>
        </DialogActions>
      </form>
    </ResponsiveDialog>
  );
}
