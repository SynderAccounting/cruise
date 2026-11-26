import { useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import type { MembershipSummary } from "@/shared/api/auth";
import { readMe } from "@/shared/api/me";
import { orgLeft } from "@/shared/api/projectAccess";
import { useAuth } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { rolesLabel } from "@/shared/roles";
import { ACCOUNT_ROUTES, LEGACY_ROUTES } from "@/shared/routes";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { membershipsOf } from "@/features/projects/projects";
import { useLeaveOrganization } from "@/features/organization/hooks";
import { MY_PROFILE_KEY, MY_TOKENS_KEY } from "./hooks";
import { buttonClass } from "./profileParts";
import { Foot, ProfileCard } from "./profileUi";

const STATUS_LABELS: Record<string, string> = { SUSPENDED: "Suspended", PENDING: "Pending", ARCHIVED: "Closed" };

/** "Developer · 3 projects": what they are there — Manager, the roles they hold in its projects, or Member — and how much they reach. */
function summaryOf(membership: MembershipSummary): string {
  const roles = membership.manager ? "Manager" : rolesLabel([...new Set(membership.projects.flatMap((project) => project.roles))]) || "Member";
  const n = membership.projects.length;
  const projects = n === 0 ? "no project" : n === 1 ? "1 project" : `${n} projects`;
  const status = membership.status !== "ACTIVE" ? STATUS_LABELS[membership.status] ?? membership.status : null;
  return [roles, projects, status].filter(Boolean).join(" · ");
}

/** Two letters of the organization's name for its mark: "Ac" for Acme. */
function markOf(name: string): string {
  const letters = name.replace(/[^\p{L}\p{N}]/gu, "");
  return (letters.charAt(0).toUpperCase() + letters.charAt(1).toLowerCase()) || "?";
}

/**
 * My profile → My organizations: each one the person belongs to — what they are there, how many projects they reach — with
 * Open now beside the one the page's role is read in, and Leave…, which asks first. Leaving names the organization it
 * leaves; the person stays here, or — left with none — goes on to `/welcome`.
 */
export function OrganizationsCard({ openNowId }: { openNowId: string | null }) {
  const user = useAuth((s) => s.user);
  const memberships = membershipsOf(user);
  const [leaving, setLeaving] = useState<MembershipSummary | null>(null);

  return (
    <ProfileCard id="profile-organizations" title="My organizations">
      {memberships.length === 0 ? (
        <p className="text-sm text-muted">
          You belong to no organization yet —{" "}
          <Link to={ACCOUNT_ROUTES.welcome} className="font-medium text-link hover:underline">
            see what you can do
          </Link>
          .
        </p>
      ) : (
        <ul className="flex flex-col">
          {memberships.map((membership) => (
            <li key={membership.id} className="flex items-center gap-3 border-t border-border-soft py-2.5 first:border-t-0 first:pt-0">
              <span aria-hidden="true" className="grid h-8 w-8 shrink-0 place-items-center rounded-lg bg-sunken text-xs font-bold text-fg">
                {markOf(membership.name)}
              </span>
              <span className="flex min-w-0 flex-1 flex-col">
                <span className="flex flex-wrap items-center gap-x-1.5 gap-y-1">
                  <b className="font-semibold text-fg [overflow-wrap:anywhere]">{membership.name}</b>
                  {membership.id === openNowId && (
                    <span className="inline-flex h-[22px] items-center rounded-full border border-blue-200 bg-accent-soft px-2 text-xs font-medium text-blue-700">
                      Open now
                    </span>
                  )}
                </span>
                <small className="text-[13px] text-faint">{summaryOf(membership)}</small>
              </span>
              <button type="button" onClick={() => setLeaving(membership)} className={buttonClass("danger")} aria-label={`Leave ${membership.name}`}>
                Leave…
              </button>
            </li>
          ))}
        </ul>
      )}
      <Foot>Leaving an organization deletes your tokens for its projects.</Foot>
      {leaving && <LeaveDialog membership={leaving} onClose={() => setLeaving(null)} />}
    </ProfileCard>
  );
}

function LeaveDialog({ membership, onClose }: { membership: MembershipSummary; onClose: () => void }) {
  const leave = useLeaveOrganization();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const addToast = useToast((s) => s.add);
  const [error, setError] = useState<string | null>(null);
  const name = membership.name;

  const confirm = async () => {
    setError(null);
    try {
      await leave.mutateAsync(membership.id);
    } catch (err) {
      setError(apiErrorMessage(err, `Could not leave ${name}.`));
      return;
    }
    orgLeft(membership.id);
    const user = await readMe();
    // What was read in the organization left is of no use any more; this page's own reads come again.
    queryClient.removeQueries({ type: "inactive" });
    void queryClient.invalidateQueries({ queryKey: MY_PROFILE_KEY });
    void queryClient.invalidateQueries({ queryKey: MY_TOKENS_KEY });
    addToast({ type: "success", title: `You left ${name}`, message: "Its projects and your tokens for them are gone from your account." });
    onClose();
    // Left with no organization: `/` says what they wait for.
    const remaining = (user ?? useAuth.getState().user)?.organizations?.filter((other) => other.id !== membership.id) ?? [];
    if (remaining.length === 0) navigate(LEGACY_ROUTES.home, { replace: true });
  };

  return (
    <ResponsiveDialog title={`Leave ${name}?`} onClose={onClose} alert>
      <p className="text-sm text-fg-2">
        You lose access to its projects at once, and your GitHub tokens for them are deleted. Your account stays, and so do your other
        organizations. If you're its only member, leaving closes {name} and archives its projects.
      </p>
      {error && (
        <p role="alert" className="whitespace-pre-line text-sm text-danger">
          {error}
        </p>
      )}
      <DialogActions>
        <button type="button" onClick={onClose} disabled={leave.isPending} className={buttonClass("secondary")}>
          Cancel
        </button>
        <button type="button" onClick={() => void confirm()} disabled={leave.isPending} className={buttonClass("solidDanger")}>
          {leave.isPending ? "Leaving…" : "Leave"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}
