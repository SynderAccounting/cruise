import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { closedByDeleteOf, namesList, organizationsOf, type AdminPerson } from "./api";
import { useDeletePerson, useSetDemo, useSetPersonEnabled, useSetPlatformAdmin } from "./hooks";
import { DialogActions } from "@/shared/ui/ResponsiveDialog";
import { Dialog } from "./Dialog";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { readMe } from "@/shared/api/me";
import { useToast } from "@/shared/hooks/useToast";

export type PersonActionKind = "disable" | "enable" | "makeAdmin" | "removeAdmin" | "makeDemo" | "removeDemo" | "delete";

function displayName(person: AdminPerson): string {
  return person.name || person.email;
}

/**
 * The confirm dialogs of AdminPeople: Disable, Make platform admin
 * and Delete account ask for a typed confirmation; Remove platform admin (own row excepted) does not — the API accepts
 * none for it — nor do Make demo account and its removal.
 */
export function PersonActionDialog({ person, kind, onClose }: { person: AdminPerson; kind: PersonActionKind; onClose: () => void }) {
  const navigate = useNavigate();
  const setEnabled = useSetPersonEnabled();
  const setAdmin = useSetPlatformAdmin();
  const setDemo = useSetDemo();
  const del = useDeletePerson();
  const [confirm, setConfirm] = useState("");
  const [error, setError] = useState<string | null>(null);
  const name = displayName(person);
  // What a delete takes with it: every organization they leave, and those it closes.
  const leaves = organizationsOf(person).map((organization) => organization.name);
  const closes = closedByDeleteOf(person);
  const pending = setEnabled.isPending || setAdmin.isPending || setDemo.isPending || del.isPending;

  const needsTypedConfirm = kind === "makeAdmin" || kind === "delete";
  const matches = !needsTypedConfirm || confirm === person.email;

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    if (!matches) return;
    setError(null);
    const fail = (fallback: string) => (err: unknown) => setError(apiErrorMessage(err, fallback));

    if (kind === "disable") {
      setEnabled.mutate({ id: person.id, enabled: false }, { onSuccess: onClose, onError: fail(`Could not disable ${name}.`) });
    } else if (kind === "enable") {
      setEnabled.mutate(
        { id: person.id, enabled: true },
        {
          onSuccess: onClose,
          onError: fail(`Could not enable ${name}.`),
        },
      );
    } else if (kind === "makeAdmin") {
      setAdmin.mutate(
        { id: person.id, admin: true, confirm },
        { onSuccess: onClose, onError: fail(`Could not make ${name} a platform admin.`) },
      );
    } else if (kind === "removeAdmin") {
      setAdmin.mutate(
        { id: person.id, admin: false },
        {
          onSuccess: () => {
            onClose();
            // Removing your own platform admin drops `useAuth`'s roles at once only after a fresh readMe(); otherwise
            // the admin shell's nav and routes still think the signed-in person holds ADMIN until the next reload.
            if (person.self) void readMe().then(() => navigate("/"));
          },
          onError: fail(`Could not remove ${name}'s platform admin.`),
        },
      );
    } else if (kind === "makeDemo" || kind === "removeDemo") {
      const demo = kind === "makeDemo";
      setDemo.mutate(
        { id: person.id, demo },
        { onSuccess: onClose, onError: fail(demo ? `Could not make ${name} a demo account.` : `Could not take demo account off ${name}.`) },
      );
    } else {
      del.mutate(
        { id: person.id, confirm },
        {
          onSuccess: (result) => {
            useToast.getState().add({ type: "success", title: "Account deleted", message: result.consequences });
            onClose();
          },
          onError: fail(`Could not delete ${name}'s account.`),
        },
      );
    }
  };

  const title =
    kind === "disable"
      ? `Disable ${name}?`
      : kind === "enable"
        ? `Enable ${name}?`
        : kind === "makeAdmin"
          ? `Make ${name} a platform admin?`
          : kind === "removeAdmin"
            ? `Remove platform admin from ${name}?`
            : kind === "makeDemo"
              ? `Make ${name} a demo account?`
              : kind === "removeDemo"
                ? `Take demo account off ${name}?`
                : `Delete ${name}'s account?`;

  return (
    <Dialog title={title} onClose={onClose}>
      <form onSubmit={submit} className="space-y-4">
        {kind === "disable" && (
          <p className="text-sm text-gray-700">{name} is signed out everywhere and can't sign in until enabled. Their tasks and agents stay.</p>
        )}
        {kind === "enable" && <p className="text-sm text-gray-700">{name} can sign in again.</p>}
        {kind === "makeAdmin" && (
          <p className="text-sm text-gray-700">
            Platform admins run every organization's status, all accounts and the server's settings. Type {person.email} to confirm.
          </p>
        )}
        {kind === "removeAdmin" && (
          <p className="text-sm text-gray-700">
            {person.self ? "You lose the admin panel at once." : `${name} loses the admin panel at once.`}
          </p>
        )}
        {kind === "makeDemo" && (
          <p className="text-sm text-gray-700">
            For a shared account whose password is public: {name} sees everything it reaches, its projects' settings included, and
            changes no setting, nothing of its own — name, GitHub tokens, ways to sign in — and no organization it leaves or makes.
            Its project roles still act on tasks.
          </p>
        )}
        {kind === "removeDemo" && (
          <p className="text-sm text-gray-700">{name} changes its own profile and organizations again, and settings as its roles allow.</p>
        )}
        {kind === "delete" && (
          <p className="text-sm text-gray-700">
            {leaves.length === 1
              ? `Deletes ${person.email} for good: they leave ${leaves[0]}, its open tasks stop naming them, their agents there are disabled. `
              : leaves.length > 1
                ? `Deletes ${person.email} for good: they leave ${namesList(leaves)}, the open tasks there stop naming them, their agents there are disabled. `
                : `Deletes ${person.email} for good. `}
            {closes.length === 1 &&
              `${name} is the only member of ${closes[0]} — deleting the account also closes ${closes[0]} and archives its projects. `}
            {closes.length > 1 &&
              `${name} is the only member of ${namesList(closes)} — deleting the account also closes each of them and archives their projects. `}
            Type {person.email} to confirm.
          </p>
        )}
        {needsTypedConfirm && (
          <label className="block">
            <span className="mb-1 block text-sm font-medium text-gray-700">
              Type <span className="font-mono">{person.email}</span> to confirm
            </span>
            <input
              value={confirm}
              onChange={(e) => setConfirm(e.target.value)}
              autoFocus
              autoComplete="off"
              spellCheck={false}
              className="input"
            />
          </label>
        )}
        {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
        <DialogActions>
          <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
            Cancel
          </button>
          <button
            type="submit"
            disabled={pending || !matches}
            className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
          >
            {pending
              ? "Working…"
              : kind === "disable"
                ? "Disable"
                : kind === "enable"
                  ? "Enable"
                  : kind === "makeAdmin"
                    ? "Make platform admin"
                    : kind === "removeAdmin"
                      ? "Remove platform admin"
                      : kind === "makeDemo"
                        ? "Make demo account"
                        : kind === "removeDemo"
                          ? "Take demo account off"
                          : "Delete account"}
          </button>
        </DialogActions>
      </form>
    </Dialog>
  );
}
