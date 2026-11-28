import { useEffect, useRef, useState } from "react";
import { Link, Navigate, Outlet, useLocation, useNavigate, useParams } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { OpenOrganizations, OrganizationNotActive } from "@/features/organization/NotActive";
import { lastProjectIn, membershipBySlug, membershipsOf } from "@/features/projects/projects";
import type { MembershipSummary } from "@/shared/api/auth";
import { readMe } from "@/shared/api/me";
import { onOrgAccessLost, wasLeft } from "@/shared/api/projectAccess";
import { useAuth, useCurrentMembership } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { ACCOUNT_ROUTES, LEGACY_ROUTES, orgPath, projectPath, withOrgSlug } from "@/shared/routes";
import { PageSkeleton } from "@/shared/ui/Skeleton";
import { UserPending } from "./UserPending";

/** The organization the query cache's answers belong to: another organization's are dropped before its pages mount. */
let cachedFor: string | null = null;

/**
 * The pages of one organization, under its address `/o/{slug}`. It finds the organization among the person's — by
 * its slug in any case — and makes it this tab's before any of its pages mount: every API call names it, and the person's
 * rights on its pages come from their membership of it alone. An address that names no organization of theirs says so;
 * one whose organization is not active says what it is. An organization the person loses while its page is open — a call
 * refused for it, or a read of the person without it — sends the tab to `/`, with a note.
 */
export function OrgScope() {
  const { orgSlug = "" } = useParams<{ orgSlug: string }>();
  const { pathname, search, hash } = useLocation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useAuth((s) => s.user);
  const userFresh = useAuth((s) => s.userFresh);
  const currentOrgId = useAuth((s) => s.currentOrgId);
  const setCurrentOrg = useAuth((s) => s.setCurrentOrg);
  const membership = membershipBySlug(user, orgSlug);
  // Only an active organization becomes the tab's: the server refuses every call in one that is not.
  const orgId = membership?.status === "ACTIVE" ? membership.id : null;
  // What this tab has open here, kept once the person's list no longer has it: the note that takes them elsewhere names it.
  const [opened, setOpened] = useState<MembershipSummary | null>(null);
  const left = useRef<string | null>(null);

  // The tab's organization, set before its pages mount — they wait for it below — so that their first requests name it.
  // Another organization's answers must not show as this one's: everything cached is dropped on a switch.
  useEffect(() => {
    if (!orgId) {
      if (useAuth.getState().currentOrgId !== null) setCurrentOrg(null);
      return;
    }
    if (cachedFor !== null && cachedFor !== orgId) {
      queryClient.removeQueries({ predicate: (query) => query.queryKey[0] !== "me" });
    }
    cachedFor = orgId;
    if (useAuth.getState().currentOrgId !== orgId) setCurrentOrg(orgId);
  }, [orgId, queryClient, setCurrentOrg]);

  // Leaving the organization's pages — for `/welcome` or the admin's, say — the tab names no organization any more.
  useEffect(() => () => setCurrentOrg(null), [setCurrentOrg]);

  useEffect(() => {
    if (membership) setOpened(membership);
  }, [membership]);

  // A call refused for this tab's organization: read the person again — it may be gone from their list.
  useEffect(() => onOrgAccessLost(() => void readMe()), []);

  // Gone from the person's fresh list while this tab had it open: on to `/`, which opens another of theirs or `/welcome`.
  const lost = !membership && userFresh && opened !== null && opened.slug.toLowerCase() === orgSlug.toLowerCase();
  useEffect(() => {
    if (!lost || !opened || left.current === opened.id) return;
    left.current = opened.id;
    if (!wasLeft(opened.id)) {
      useToast.getState().add({ type: "warning", title: "Access changed", message: `You are no longer a member of ${opened.name}` });
    }
    navigate(LEGACY_ROUTES.home, { replace: true });
  }, [lost, opened, navigate]);

  // Nobody stored; or the stored list lacks the organization, which may be new to the person: wait for the server to say.
  if (!user || (!membership && !userFresh)) return <UserPending />;
  if (lost) return <PageSkeleton />;
  if (!membership) return <NoSuchOrganization slug={orgSlug} organizations={membershipsOf(user)} />;
  if (membership.status !== "ACTIVE") {
    const others = membershipsOf(user).filter((other) => other.id !== membership.id && other.status === "ACTIVE");
    return <OrganizationNotActive organization={membership} others={others} />;
  }
  if (orgSlug !== membership.slug) return <Navigate to={withOrgSlug(pathname, membership.slug) + search + hash} replace />;
  if (currentOrgId !== membership.id) return <PageSkeleton />;
  return <Outlet />;
}

/**
 * `/o/{slug}` alone: the organization's start page — the project the person opened last in it, else the oldest they
 * reach there; a manager of one with no project yet goes to its checklist.
 */
export function ToOrgStart() {
  const membership = useCurrentMembership();
  const user = useAuth((s) => s.user);
  if (!membership) return <PageSkeleton />;
  const project = lastProjectIn(membership, user);
  if (project) return <Navigate to={projectPath(membership.slug, project.key)} replace />;
  if (membership.manager) return <Navigate to={orgPath(membership.slug, "getStarted")} replace />;
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">You have no project in {membership.name} yet</h2>
      <p className="mt-2 text-sm text-gray-600">Ask one of its managers for access.</p>
    </div>
  );
}

/** The address names no organization of the person's: one that does not exist, or one they are not a member of. */
function NoSuchOrganization({ slug, organizations }: { slug: string; organizations: MembershipSummary[] }) {
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">Organization not found</h2>
      <p className="mt-2 text-sm text-gray-600">
        You are not a member of <span className="font-mono">{slug}</span>, or it does not exist.
      </p>
      {organizations.length > 0 ? (
        <OpenOrganizations organizations={organizations} lead="Open one of yours:" />
      ) : (
        <p className="mt-4 text-sm text-gray-700">
          You belong to no organization yet —{" "}
          <Link to={ACCOUNT_ROUTES.welcome} className="font-medium text-blue-700 hover:text-blue-900">
            see what you can do
          </Link>
          .
        </p>
      )}
    </div>
  );
}
