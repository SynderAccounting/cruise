import { useState } from "react";
import type { SignInProvider } from "@/shared/api/auth";
import { PROVIDER_NAMES } from "@/features/account/api";
import { ArrowLeft, Pencil } from "lucide-react";
import type { Member, OrgProject } from "./api";
import { useRemoveMember, useUpdateMember } from "./hooks";
import { OrgRolePicker } from "./OrgRolePicker";
import { changeLines, changesOf, displayName, draftOf, holdsDeveloper, initials, type MemberDraft } from "./people";
import { ProjectAccessTable } from "./ProjectAccessTable";
import { useQaAvailable } from "@/features/organization/hooks";
import { apiErrorCode, apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth, useCurrentMembership } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { useToast } from "@/shared/hooks/useToast";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { UnsavedChangesBar } from "@/shared/ui/UnsavedChangesBar";

const SECONDARY = "h-11 tablet:h-9 rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50";
const DANGER = "h-11 tablet:h-9 rounded-lg border border-red-300 bg-surface px-3.5 text-sm font-medium text-red-700 hover:bg-red-50 disabled:opacity-50";

/**
 * One person, as the Members page draws them: their name, organization role, access to each project with its roles, and their
 * account. Everything but removing them goes out together on "Save changes", as one request that writes all of it or,
 * refused, none of it — the refusal stays in the bar with the edits. The bar (the Settings one) stays in view at the
 * bottom while there are changes. A person who belongs to another organization too keeps their own name and their
 * account: the server refuses a rename or a Disable of them (`SHARED_ACCOUNT`), and its reason shows by the control.
 * [onBack]: the way back to the list where the page shows one pane at a time.
 */
export function MemberPanel({
  member,
  projects,
  onDeleted,
  onBack,
}: {
  member: Member;
  projects: OrgProject[];
  onDeleted: () => void;
  onBack?: () => void;
}) {
  const qa = useQaAvailable();
  const organization = useCurrentMembership()?.name ?? "the organization";
  const { hasRole } = useAuth();
  const [base, setBase] = useState<MemberDraft>(() => draftOf(member, projects));
  const [draft, setDraft] = useState<MemberDraft>(base);
  const [editingName, setEditingName] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // A refusal that is about one control — the name, or Disable — said beside it.
  const [refused, setRefused] = useState<{ at: "name" | "account"; message: string } | null>(null);
  const [removeError, setRemoveError] = useState<string | null>(null);
  const [removing, setRemoving] = useState(false);
  const update = useUpdateMember();
  const removeMember = useRemoveMember();
  const changes = changesOf(base, draft);
  const lines = changes ? changeLines(base, draft, projects) : [];
  const touch = useShellMode() === "phone";
  const manager = draft.orgRole === "MANAGER";
  const busy = update.isPending || removeMember.isPending;
  // The projects where they would be a Developer with no GitHub token to work under: tokens are per project.
  const withoutToken = draft.projects
    .filter((row) => (manager || row.access) && row.roles.includes("DEVELOPER"))
    .filter((row) => !(member.githubTokenProjectIds ?? []).includes(row.projectId))
    .map((row) => projects.find((project) => project.id === row.projectId)?.name ?? "a project");

  const edit = (change: Partial<MemberDraft>) => setDraft((current) => ({ ...current, ...change }));

  const save = () => {
    if (!changes) return;
    setError(null);
    setRefused(null);
    update.mutate(
      { userId: member.userId, data: changes },
      {
        onSuccess: (updated) => {
          const next = draftOf(updated, projects);
          setBase(next);
          setDraft(next);
          setEditingName(false);
        },
        onError: (err) => {
          const message = apiErrorMessage(err, "Could not save — see server logs.");
          // Their account is shared with another organization: the name, or Disable, is not this page's to change.
          if (apiErrorCode(err) === "SHARED_ACCOUNT") {
            const at = changes.enabled === false ? "account" : "name";
            setRefused({ at, message });
            setError(at === "account" ? "Not saved — see Account." : "Not saved — see the name.");
          } else {
            setError(message);
          }
        },
      },
    );
  };

  const cancel = () => {
    setDraft(base);
    setEditingName(false);
    setError(null);
    setRefused(null);
  };

  const shownName = displayName({ firstName: draft.firstName || null, lastName: draft.lastName || null, email: member.email });

  return (
    <div>
      {onBack && (
        <div className="border-b border-gray-200 px-3 py-1.5 @3xl:hidden">
          <button
            id="member-panel-back"
            type="button"
            onClick={onBack}
            className="inline-flex h-10 items-center gap-1.5 rounded-lg px-2 text-sm font-medium text-gray-700 hover:text-gray-900"
          >
            <ArrowLeft className="h-4 w-4" aria-hidden="true" /> All people
          </button>
        </div>
      )}
      <div className="flex flex-wrap items-center gap-4 border-b border-gray-200 px-4 py-4 tablet:px-6 tablet:py-5">
        <span
          aria-hidden="true"
          className="grid h-11 w-11 shrink-0 place-items-center rounded-full bg-blue-100 text-[15px] font-semibold text-blue-700"
        >
          {initials(member)}
        </span>
        <div className="min-w-0 flex-1">
          {editingName ? (
            <div className="grid max-w-md grid-cols-1 gap-2 min-[420px]:grid-cols-2">
              <input
                aria-label="First name"
                placeholder="First name"
                value={draft.firstName}
                onChange={(e) => edit({ firstName: e.target.value })}
                className="input"
              />
              <input
                aria-label="Last name"
                placeholder="Last name"
                value={draft.lastName}
                onChange={(e) => edit({ lastName: e.target.value })}
                className="input"
              />
            </div>
          ) : (
            <h2 className="flex items-center gap-2 text-lg font-semibold text-gray-900">
              <span className="truncate">{shownName}</span>
              <button
                type="button"
                onClick={() => setEditingName(true)}
                title="Edit name"
                aria-label="Edit name"
                className="grid h-9 w-9 shrink-0 place-items-center rounded-lg text-gray-500 hover:bg-gray-100 hover:text-gray-700"
              >
                <Pencil className="h-4 w-4" aria-hidden="true" />
              </button>
            </h2>
          )}
          {refused?.at === "name" && (
            <p role="alert" className="mt-1 whitespace-pre-line text-[13px] text-red-700">
              {refused.message}
            </p>
          )}
          <p className="break-all text-sm text-gray-600">{member.email}</p>
          <p className="text-xs text-gray-500">Signs in with {signInMethodsText(member.signInMethods)}</p>
        </div>
      </div>

      <div className="flex flex-col gap-5 px-4 py-5 tablet:px-6">
        <OrgRolePicker name={`org-role-${member.userId}`} value={draft.orgRole} onChange={(orgRole) => edit({ orgRole })} />

        <div>
          <h3 className="text-base font-semibold text-gray-900">Project access</h3>
          <p className="mb-3 mt-0.5 text-[13px] text-gray-600">{qa ? "Developer, QA and Product Owner" : "Developer and Product Owner"} can also be picked by the person; Lead and Project Manager only by a manager.</p>
          <ProjectAccessTable projects={projects} rows={draft.projects} manager={manager} onChange={(rows) => edit({ projects: rows })} />
          {withoutToken.length > 0 && holdsDeveloper(draft.projects, manager) && (
            <p className="mt-2 text-[13px] text-amber-700">
              No GitHub token for {withoutToken.join(", ")}: their Developer work there fails until they add one on their My profile page.
            </p>
          )}
        </div>

        <div className="flex flex-wrap items-start justify-between gap-3 rounded-lg border border-gray-200 px-4 py-3">
          <div className="min-w-0 flex-1">
            <h3 className="text-sm font-semibold text-gray-900">Account</h3>
            <p className="text-sm text-gray-700">
              {draft.enabled ? "Enabled" : "Disabled"}
              {draft.enabled !== base.enabled && <span className="text-gray-500"> — saved when you press Save changes</span>}
            </p>
            <p className="mt-1 text-xs text-gray-500">
              Remove takes someone out of the organization; Disable stops them signing in anywhere.
            </p>
            {refused?.at === "account" && (
              <p role="alert" className="mt-1.5 whitespace-pre-line text-[13px] text-red-700">
                {refused.message}
              </p>
            )}
          </div>
          {draft.enabled ? (
            member.canDisable && (
              <button type="button" onClick={() => edit({ enabled: false })} disabled={busy} className={SECONDARY}>
                Disable
              </button>
            )
          ) : member.disabledByPlatform && !hasRole("ADMIN") ? (
            <p className="max-w-xs text-xs text-gray-500">A platform admin disabled this account — only a platform admin can enable it again.</p>
          ) : (
            <button type="button" onClick={() => edit({ enabled: true })} disabled={busy} className={SECONDARY}>
              Enable
            </button>
          )}
        </div>

        {member.canRemove && (
          <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-red-200 px-4 py-3">
            <div className="min-w-0">
              <h3 className="text-sm font-semibold text-red-700">Remove from organization</h3>
              <p className="text-xs text-gray-500">Takes them out of {organization}; their account stays.</p>
            </div>
            <button type="button" onClick={() => setRemoving(true)} disabled={busy} className={DANGER}>
              Remove…
            </button>
          </div>
        )}

        {/* A refused save is said in the bar beside the changes; a refused Remove here, under its button. */}
        {removeError && (
          <p role="alert" className="whitespace-pre-line text-[13px] text-red-700">
            {removeError}
          </p>
        )}
        <UnsavedChangesBar lines={lines} saving={update.isPending} error={error} touch={touch} onDiscard={cancel} onSave={save} />
      </div>

      {removing && (
        <RemoveMemberDialog
          name={shownName}
          organization={organization}
          busy={removeMember.isPending}
          onCancel={() => setRemoving(false)}
          onConfirm={() => {
            setRemoveError(null);
            removeMember.mutate(member.userId, {
              onSuccess: () => {
                useToast.getState().add({ type: "success", title: `Removed from ${organization}`, message: member.email });
                setRemoving(false);
                onDeleted();
              },
              onError: (err) => {
                setRemoving(false);
                setRemoveError(apiErrorMessage(err, `Could not remove ${member.email}`));
              },
            });
          }}
        />
      )}
    </div>
  );
}

/** "Remove {name} from {org}?" — what leaving takes with it, before the request fires. */
function RemoveMemberDialog({
  name,
  organization,
  busy,
  onCancel,
  onConfirm,
}: {
  name: string;
  organization: string;
  busy: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  return (
    <ResponsiveDialog
      alert
      title={`Remove ${name} from ${organization}?`}
      description={`They lose access to every project of ${organization} at once and their open portal tabs disconnect. Their account stays — they can be invited again. Open tasks they own get no owner until someone acts on them; their agents here are disabled.`}
      onClose={onCancel}
    >
      <DialogActions>
        <button type="button" onClick={onCancel} disabled={busy} className={SECONDARY}>
          Cancel
        </button>
        <button type="button" onClick={onConfirm} disabled={busy} className={DANGER}>
          {busy ? "Removing…" : "Remove"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}

/** "Google, GitHub and a password": how the person can sign in, as the members list reports it. */
function signInMethodsText(methods: string[]): string {
  const names = methods.map((m) => (m === "PASSWORD" ? "a password" : PROVIDER_NAMES[m as SignInProvider] ?? m));
  if (names.length === 0) return "nothing yet";
  return names.length === 1 ? names[0] : `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`;
}
