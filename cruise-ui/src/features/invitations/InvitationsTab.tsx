import { useState } from "react";
import type { OrgProject } from "@/features/members/api";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { ORG_ROLE_LABELS, rolesLabel } from "@/shared/roles";
import { Skeleton } from "@/shared/ui/Skeleton";
import {
  ORG_INVITATIONS,
  tooManyInvitations,
  type InvitationListItem,
  type InvitationSendResult,
  type InvitationsScope,
} from "./api";
import type { InviteFormInitial } from "./InviteForm";
import { useInvitations, useNewInvitationLink, useResendInvitation, useRevokeInvitation } from "./hooks";

const ACTION = "inline-flex h-8 items-center rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50";
const DANGER = "inline-flex h-8 items-center rounded-lg border border-red-300 bg-surface px-3 text-[13px] font-medium text-red-700 hover:bg-red-50 disabled:opacity-50";

/** "Backend · Developer, QA — Web · Lead", or "Organization only" when nothing was granted. */
function projectsLine(item: InvitationListItem): string {
  if (item.projects.length === 0) return "Organization only";
  return item.projects
    .map((p) => (p.roles.length > 0 ? `${p.name} · ${rolesLabel(p.roles)}` : p.name))
    .join(" — ");
}

function daysBetween(iso: string): number {
  return Math.round((new Date(iso).getTime() - Date.now()) / 86_400_000);
}

/** "Invited by Alex Morgan · expires in 6 days" / "Expired 2 days ago" / "Declined 1 day ago". */
function statusLine(item: InvitationListItem): string {
  if (item.status === "PENDING") {
    const days = daysBetween(item.expiresAt);
    const inviter = item.invitedBy ? `Invited by ${item.invitedBy.name}` : "Invited";
    const expiry = days <= 0 ? "expires today" : `expires in ${days} day${days === 1 ? "" : "s"}`;
    return `${inviter} · ${expiry}`;
  }
  // EXPIRED has no status change of its own to go by: the sweep that marks it stale runs up to a day late, and one
  // reissued from EXPIRED and lapsed again would show its reissue time instead. expiresAt is when it actually lapsed.
  const since = item.status === "EXPIRED" ? item.expiresAt : (item.statusChangedAt ?? item.expiresAt);
  const days = Math.abs(daysBetween(since));
  const ago = days === 0 ? "today" : `${days} day${days === 1 ? "" : "s"} ago`;
  return item.status === "EXPIRED" ? `Expired ${ago}` : `Declined ${ago}`;
}

/** The declined invitation's fields, as "Invite again" prefills Invite: every live project, access from its grants. */
function initialFromInvitation(item: InvitationListItem, projects: OrgProject[]): InviteFormInitial {
  const held = new Map(item.projects.map((p) => [p.projectId, p.roles]));
  return {
    email: item.email,
    orgRole: item.orgRole,
    rows: projects.map((p) => ({ projectId: p.id, access: held.has(p.id), roles: held.get(p.id) ?? [] })),
  };
}

/**
 * Members's "Invitations (N)": PENDING and DECLINED rows, newest first, each with its own actions — Resend
 * email / Copy new link / Revoke on an open or expired one, Invite again on a declined one. Accepted and revoked
 * invitations are not listed: the person is under People, and a revoked one is gone. A project's People page
 * shows its own [scope]: a row its project managers may not act on ([manageable] false) is shown without actions, and says
 * whose it is.
 */
export function InvitationsTab({
  projects,
  onInviteAgain,
  scope = ORG_INVITATIONS,
  manageable = () => true,
}: {
  projects: OrgProject[];
  onInviteAgain: (initial: InviteFormInitial) => void;
  scope?: InvitationsScope;
  manageable?: (item: InvitationListItem) => boolean;
}) {
  const { data, isLoading, error, refetch } = useInvitations(true, scope);
  const items = data?.invitations ?? [];

  if (isLoading) {
    return (
      <div className="flex flex-col gap-4 p-4" aria-busy="true">
        {Array.from({ length: 3 }).map((_, i) => (
          <div key={i} className="space-y-1.5">
            <Skeleton className="h-3.5 w-48" />
            <Skeleton className="h-3 w-64" />
          </div>
        ))}
      </div>
    );
  }
  if (error) {
    return (
      <p className="p-6 text-center text-sm text-gray-600">
        Could not load invitations —{" "}
        <button type="button" onClick={() => refetch()} className="font-medium text-blue-700 hover:text-blue-900">
          retry
        </button>
      </p>
    );
  }
  if (items.length === 0) {
    return <p className="p-6 text-center text-sm text-gray-500">No open invitations. Invite people to give them a role and projects.</p>;
  }

  return (
    <ul className="divide-y divide-gray-100 px-4">
      {items.map((item) => (
        <InvitationRow key={item.id} item={item} projects={projects} onInviteAgain={onInviteAgain} scope={scope} manageable={manageable(item)} />
      ))}
    </ul>
  );
}

function InvitationRow({
  item,
  projects,
  onInviteAgain,
  scope,
  manageable,
}: {
  item: InvitationListItem;
  projects: OrgProject[];
  onInviteAgain: (initial: InviteFormInitial) => void;
  scope: InvitationsScope;
  manageable: boolean;
}) {
  const resend = useResendInvitation(scope);
  const newLink = useNewInvitationLink(scope);
  const revoke = useRevokeInvitation(scope);
  const [linkResult, setLinkResult] = useState<InvitationSendResult | null>(null);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const busy = resend.isPending || newLink.isPending || revoke.isPending;

  const doResend = () => {
    setError(null);
    resend.mutate(item.id, {
      onSuccess: (result) => {
        setLinkResult(result);
        setCopied(false);
      },
      onError: (err) => setError(tooManyInvitations(err) ?? apiErrorMessage(err, "Could not resend the invitation.")),
    });
  };

  const doNewLink = () => {
    if (!confirm("The emailed link stops working. Make a new link?")) return;
    setError(null);
    newLink.mutate(item.id, {
      onSuccess: (result) => {
        setLinkResult(result);
        setCopied(false);
      },
      onError: (err) => setError(tooManyInvitations(err) ?? apiErrorMessage(err, "Could not make a new link.")),
    });
  };

  const doRevoke = () => {
    const verb = item.status === "EXPIRED" ? "Remove" : "Revoke";
    if (!confirm(`${verb} the invitation to ${item.email}?`)) return;
    setError(null);
    revoke.mutate(item.id, { onError: (err) => setError(apiErrorMessage(err, "Could not revoke the invitation.")) });
  };

  const copyLink = () => {
    if (!linkResult) return;
    void navigator.clipboard?.writeText(linkResult.link).then(() => setCopied(true));
  };

  return (
    <li className="flex flex-col gap-2 py-3">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <p className="flex flex-wrap items-center gap-2 text-sm font-medium text-gray-900">
            <span className="truncate">{item.email}</span>
            {item.orgRole === "MANAGER" && (
              <span className="rounded-full bg-red-50 px-2 py-0.5 text-xs font-semibold text-red-700">{ORG_ROLE_LABELS.MANAGER}</span>
            )}
          </p>
          <p className="mt-0.5 text-xs text-gray-600">{projectsLine(item)}</p>
          <p className="mt-0.5 text-xs text-gray-500">{statusLine(item)}</p>
          {!manageable && (
            <p className="mt-0.5 text-xs text-gray-500">An organization manager's invitation: only they change it.</p>
          )}
        </div>
        <div className="flex shrink-0 flex-wrap gap-2">
          {manageable && (item.status === "PENDING" || item.status === "EXPIRED") && (
            <>
              <button type="button" disabled={busy} onClick={doResend} className={ACTION}>
                Resend email
              </button>
              <button type="button" disabled={busy} onClick={doNewLink} className={ACTION}>
                Copy new link
              </button>
              <button type="button" disabled={busy} onClick={doRevoke} className={DANGER}>
                {item.status === "EXPIRED" ? "Remove" : "Revoke"}
              </button>
            </>
          )}
          {manageable && item.status === "DECLINED" && (
            <button type="button" onClick={() => onInviteAgain(initialFromInvitation(item, projects))} className={ACTION}>
              Invite again
            </button>
          )}
        </div>
      </div>
      {linkResult && (
        <div className="flex flex-wrap items-center gap-2 rounded-lg border border-gray-200 bg-gray-50 p-2">
          <input
            readOnly
            value={linkResult.link}
            onFocus={(e) => e.currentTarget.select()}
            className="input min-w-0 flex-1 font-mono text-xs"
          />
          <button type="button" onClick={copyLink} className={ACTION}>
            {copied ? "Copied" : "Copy link"}
          </button>
        </div>
      )}
      {error && <p className="whitespace-pre-line text-xs text-red-700">{error}</p>}
    </li>
  );
}
