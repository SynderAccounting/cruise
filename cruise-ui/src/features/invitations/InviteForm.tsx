import { useState, type FormEvent } from "react";
import { Check, Copy } from "lucide-react";
import type { OrgProject, OrgRole } from "@/features/members/api";
import { OrgRolePicker } from "@/features/members/OrgRolePicker";
import type { ProjectRow } from "@/features/members/people";
import { ProjectAccessTable } from "@/features/members/ProjectAccessTable";
import { RoleToggles } from "@/features/members/RoleToggles";
import { fieldErrors } from "@/features/account/api";
import { useQaAvailable } from "@/features/organization/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { DialogActions } from "@/shared/ui/ResponsiveDialog";
import { currentMembership, useAuth } from "@/shared/hooks/useAuth";
import { PROJECT_ROLES } from "@/shared/roles";
import { invitationIdOf, invitationRefusalCode, ORG_INVITATIONS, tooManyInvitations, type InvitationSendResult, type InvitationsScope } from "./api";
import { useCreateInvitation, useInvitations, useResendInvitation } from "./hooks";

/** What to start the form from — blank by default, or a past invitation's fields ("Invite again"). */
export interface InviteFormInitial {
  email: string;
  orgRole: OrgRole;
  rows: ProjectRow[];
}

/** The form's first rows, blank: the open project on, Developer ticked — the default "Add person" used. */
function startingRows(projects: OrgProject[], openProjectId: string | null): ProjectRow[] {
  const first = projects.find((p) => p.id === openProjectId) ?? projects[0];
  return projects.map((p) =>
    p.id === first?.id ? { projectId: p.id, access: true, roles: ["DEVELOPER"] } : { projectId: p.id, access: false, roles: [] },
  );
}

export interface InviteFormProps {
  /** The organization's live projects, oldest first; a project's form (below), that project alone. */
  projects: OrgProject[];
  /**
   * A project's People page: the invitation is to this project alone, as a member — no organization role, only the
   * roles in it — and goes through the project's own invitations ([scope]).
   */
  project?: OrgProject;
  scope?: InvitationsScope;
  initial?: InviteFormInitial;
  /** Called after each invitation is sent (create, or the Resend offered on a 409 `INVITATION_EXISTS`). */
  onSent?: (result: InvitationSendResult) => void;
  /** Shown beside Send invitation in the compose state; omitted when the host has its own way out (the wizard's Skip). */
  onCancel?: () => void;
  /** Shown after a send, beside Invite another; omitted when the host has its own way on (the wizard's Continue). */
  onDone?: () => void;
  submitLabel?: string;
}

/**
 * Invite's body: email, organization role, projects and roles, Send invitation — then the sent state with
 * the link to copy. Shared by the Members modal, the wizard's step 3 and a project's People page (one component); on the People page it asks only for the roles in that [project]. The host supplies [onCancel] / [onDone] for
 * its own chrome and may use [onSent] to keep a running list of who was invited.
 */
export function InviteForm({
  projects,
  project,
  scope = ORG_INVITATIONS,
  initial,
  onSent,
  onCancel,
  onDone,
  submitLabel = "Send invitation",
}: InviteFormProps) {
  const qa = useQaAvailable();
  // Members is an organization's page, in no project: the project the manager was last in there stands for "the open one".
  const openProjectId = useAuth((s) => s.currentProjectId ?? currentMembership(s)?.lastProjectId ?? null);
  const [email, setEmail] = useState(initial?.email ?? "");
  const [orgRole, setOrgRole] = useState<OrgRole>(initial?.orgRole ?? "MEMBER");
  const [rows, setRows] = useState<ProjectRow[]>(() => initial?.rows ?? startingRows(projects, openProjectId));
  const [error, setError] = useState<string | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [existingId, setExistingId] = useState<string | null>(null);
  const [sent, setSent] = useState<InvitationSendResult | null>(null);
  const create = useCreateInvitation(scope);
  const resend = useResendInvitation(scope);
  // A project's form offers Resend only for an invitation its manager may act on: the server marks those `editable`.
  const listed = useInvitations(!!project, scope);
  const canResendExisting = !project || (listed.data?.invitations.find((item) => item.id === existingId)?.editable ?? false);
  // A project's form: its one row, always on — the invitation is to it.
  const projectRow = project ? (rows.find((row) => row.projectId === project.id) ?? { projectId: project.id, access: true, roles: [] }) : null;
  const projectRoles = PROJECT_ROLES.filter((role) => (qa && project?.qa !== false) || role !== "QA" || projectRow?.roles.includes("QA"));

  const reset = () => {
    setEmail("");
    setOrgRole("MEMBER");
    setRows(startingRows(projects, openProjectId));
    setError(null);
    setErrors({});
    setExistingId(null);
  };

  const submit = (event: FormEvent) => {
    event.preventDefault();
    setError(null);
    setErrors({});
    setExistingId(null);
    create.mutate(
      project && projectRow
        ? { email: email.trim(), orgRole: "MEMBER", projects: [{ projectId: project.id, roles: projectRow.roles }] }
        : {
            email: email.trim(),
            orgRole,
            projects: rows.filter((row) => row.access).map((row) => ({ projectId: row.projectId, roles: row.roles })),
          },
      {
        onSuccess: (result) => {
          setSent(result);
          onSent?.(result);
        },
        onError: (err) => {
          const code = invitationRefusalCode(err);
          if (code === "INVITATION_EXISTS") setExistingId(invitationIdOf(err) ?? null);
          setErrors(fieldErrors(err));
          setError(tooManyInvitations(err) ?? apiErrorMessage(err, "Could not send the invitation."));
        },
      },
    );
  };

  const resendExisting = () => {
    if (!existingId) return;
    setError(null);
    resend.mutate(existingId, {
      onSuccess: (result) => {
        setSent(result);
        setExistingId(null);
        onSent?.(result);
      },
      onError: (err) => setError(tooManyInvitations(err) ?? apiErrorMessage(err, "Could not resend the invitation.")),
    });
  };

  if (sent) {
    return (
      <SentInvite
        result={sent}
        onInviteAnother={() => {
          reset();
          setSent(null);
        }}
        onDone={onDone}
      />
    );
  }

  return (
    <form onSubmit={submit} className="space-y-4">
      <label className="block">
        <span className="mb-1 block text-sm font-medium text-gray-700">Email</span>
        <input
          type="email"
          required
          autoFocus
          placeholder="jordan@example.com"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          className="input h-11 tablet:h-10"
        />
        {errors.email ? (
          <span className="mt-1 block text-xs text-red-700">{errors.email}</span>
        ) : (
          <span className="mt-1 block text-xs text-gray-500">Only this address can accept the invitation.</span>
        )}
      </label>

      {project && projectRow ? (
        <div>
          <h4 className="text-base font-semibold text-gray-900">Roles in {project.name}</h4>
          <p className="mb-3 mt-0.5 text-[13px] text-gray-600">
            {qa ? "Developer, QA and Product Owner" : "Developer and Product Owner"} can also be picked by the person; Lead and Project Manager only by a manager.
          </p>
          <RoleToggles
            roles={projectRoles}
            value={projectRow.roles}
            label={`Roles in ${project.name}`}
            onChange={(roles) => setRows([{ projectId: project.id, access: true, roles }])}
          />
        </div>
      ) : (
        <>
          <OrgRolePicker name="invite-org-role" value={orgRole} onChange={setOrgRole} />

          <div>
            <h4 className="text-base font-semibold text-gray-900">Projects and roles</h4>
            <p className="mb-3 mt-0.5 text-[13px] text-gray-600">
              {qa ? "Developer, QA and Product Owner" : "Developer and Product Owner"} can also be picked by the person; Lead and Project Manager only by a manager.
            </p>
            <ProjectAccessTable projects={projects} rows={rows} manager={orgRole === "MANAGER"} onChange={setRows} />
          </div>
        </>
      )}

      <p className="text-xs text-gray-500">We'll email a link valid for 7 days. You can also copy it after sending.</p>

      {error && (
        <p className="whitespace-pre-line text-sm text-red-700">
          {error}
          {existingId && canResendExisting && (
            <>
              {" "}
              <button type="button" onClick={resendExisting} className="font-medium text-red-700 underline hover:text-red-900">
                Resend
              </button>
            </>
          )}
        </p>
      )}

      <DialogActions>
        {onCancel && (
          <button
            type="button"
            onClick={onCancel}
            className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200"
          >
            Cancel
          </button>
        )}
        <button
          type="submit"
          disabled={create.isPending || resend.isPending}
          className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {create.isPending ? "Sending…" : submitLabel}
        </button>
      </DialogActions>
    </form>
  );
}

/** The sent state: what happened, the link to copy, and the way on — Invite another, and Done when offered. */
function SentInvite({
  result,
  onInviteAnother,
  onDone,
}: {
  result: InvitationSendResult;
  onInviteAnother: () => void;
  onDone?: () => void;
}) {
  const [copied, setCopied] = useState(false);
  const copy = () => {
    void navigator.clipboard?.writeText(result.link).then(() => setCopied(true));
  };

  return (
    <div className="space-y-4">
      <div className="flex items-start gap-3 rounded-lg border border-emerald-200 bg-emerald-50 px-3.5 py-3">
        <Check className="mt-0.5 h-4 w-4 shrink-0 text-emerald-700" aria-hidden="true" />
        <p className="text-sm text-emerald-800">
          {result.emailSent
            ? `Invitation sent to ${result.invitation.email}.`
            : "Email delivery isn't set up on this Cruise — copy the link and send it yourself."}
        </p>
      </div>
      <label className="block">
        <span className="mb-1 block text-sm font-medium text-gray-700">Invitation link</span>
        <div className="flex flex-wrap gap-2">
          <input
            type="text"
            readOnly
            value={result.link}
            onFocus={(e) => e.currentTarget.select()}
            className="input min-w-0 flex-[1_1_200px] font-mono text-xs"
          />
          <button
            type="button"
            onClick={copy}
            className="inline-flex h-10 shrink-0 items-center gap-2 rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
          >
            <Copy className="h-4 w-4" aria-hidden="true" />
            {copied ? "Copied" : "Copy link"}
          </button>
        </div>
      </label>
      <DialogActions>
        <button
          type="button"
          onClick={onInviteAnother}
          className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200"
        >
          Invite another
        </button>
        {onDone && (
          <button
            type="button"
            onClick={onDone}
            className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500"
          >
            Done
          </button>
        )}
      </DialogActions>
    </div>
  );
}
