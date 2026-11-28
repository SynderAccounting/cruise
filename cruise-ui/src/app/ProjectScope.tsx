import { useEffect, useRef, useState } from "react";
import { Link, Navigate, Outlet, useLocation, useNavigate, useParams } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { useOrganization, useProjectsPage } from "@/features/organization/hooks";
import { projectsApi, type OrgProjectRow } from "@/features/projects/api";
import { useOrgProjects, useUpdateProject } from "@/features/projects/hooks";
import { lastProjectIn, projectByKey } from "@/features/projects/projects";
import { useProjectSwitcher } from "@/features/projects/switcherState";
import type { ProjectSummary } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { readMe } from "@/shared/api/me";
import { onProjectAccessLost, projectStillReachable } from "@/shared/api/projectAccess";
import { currentMembership, useAuth, useCurrentMembership, useOrgSlug } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { LEGACY_ROUTES, orgPath, projectPath, switchedPath, withProjectKey } from "@/shared/routes";
import { PageSkeleton } from "@/shared/ui/Skeleton";
import { UserPending } from "./UserPending";

/** The project the query cache's answers belong to: another project's are dropped before a project's pages mount. */
let cachedFor: string | null = null;

/**
 * The pages of one project, under its address `/o/{org}/p/{key}`. It finds the
 * project among those the person can open in the tab's organization — by its key in any case, as the server matches it —
 * and makes it this tab's before any of its pages mount: every API call names it, and the live topics follow it. It tells the server this is the project the person opened last. An
 * address that names no project of theirs says so. A project the person loses while its page is open — a call or a live
 * topic refused for it — sends the tab to one they still reach, with a note.
 */
export function ProjectScope() {
  const { projectKey = "" } = useParams<{ projectKey: string }>();
  const { pathname, search } = useLocation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useAuth((s) => s.user);
  const userFresh = useAuth((s) => s.userFresh);
  const currentProjectId = useAuth((s) => s.currentProjectId);
  const setCurrentProject = useAuth((s) => s.setCurrentProject);
  // OrgScope, above, has made the address's organization the tab's: the project is looked for in it alone.
  const membership = useCurrentMembership();
  const orgSlug = membership?.slug ?? "";
  const project = projectByKey(membership, projectKey);
  const projectId = project?.id ?? null;
  // What this tab has open here, kept once the person's list no longer has it: the note that takes them elsewhere names it.
  const [opened, setOpened] = useState<ProjectSummary | null>(null);
  const left = useRef<string | null>(null);

  // This tab's project, set before its pages mount — they wait for it below — so that their first requests name it. Another
  // project's answers must not show as this one's: the queries its pages let go of as they went are dropped first. A
  // passive effect, not a layout one: React lets go of a departed page's queries only in this phase, before this runs.
  useEffect(() => {
    // An address that names none of the person's projects — Back to one taken from them, say: the tab works in none.
    if (!projectId) {
      if (useAuth.getState().currentProjectId !== null) setCurrentProject(null);
      return;
    }
    if (cachedFor !== null && cachedFor !== projectId) {
      queryClient.removeQueries({ predicate: (query) => query.getObserversCount() === 0 });
    }
    cachedFor = projectId;
    if (useAuth.getState().currentProjectId !== projectId) setCurrentProject(projectId);
  }, [projectId, queryClient, setCurrentProject]);

  // Leaving the project's pages — for an organization's page, say — the tab names no project any more.
  useEffect(() => () => setCurrentProject(null), [setCurrentProject]);

  // The project the person opened last: the portal opens it after sign-in, and what names no project runs in it. Until
  // the server has taken it, a read of the person does not undo it here.
  useEffect(() => {
    if (!projectId) return;
    useAuth.getState().setLastProject(projectId);
    projectsApi
      .rememberLast(projectId)
      .then(() => useAuth.getState().lastProjectSaved(projectId))
      .catch(() => {});
  }, [projectId]);

  useEffect(() => {
    if (project) setOpened(project);
  }, [project]);

  // A call or a live topic refused for this tab's project: read the person again — the project may be gone from their list.
  // Still on it, the project is in reach, and a topic refused in it is one of its own the person may not follow.
  useEffect(
    () =>
      onProjectAccessLost(() => {
        const { currentProjectId: checked, currentOrgId } = useAuth.getState();
        void readMe().then((fresh) => {
          const reachable = fresh?.organizations?.find((membership) => membership.id === currentOrgId)?.projects ?? [];
          if (checked && reachable.some((project) => project.id === checked)) projectStillReachable(checked);
        });
      }),
    [],
  );

  // Gone from the person's fresh list while this tab had it open: on to the same page of a project they still reach in this
  // organization, else to `/`, which opens another organization of theirs.
  const lost = !project && userFresh && opened !== null && opened.key.toLowerCase() === projectKey.toLowerCase();
  useEffect(() => {
    if (!lost || !opened || left.current === opened.id) return;
    left.current = opened.id;
    const state = useAuth.getState();
    const stillIn = currentMembership(state);
    const next = lastProjectIn(stillIn, state.user);
    useToast.getState().add({ type: "warning", title: "Access changed", message: `You no longer have access to ${opened.name}` });
    navigate(stillIn && next ? switchedPath(pathname, stillIn.slug, next.key) : LEGACY_ROUTES.home, { replace: true });
  }, [lost, opened, navigate, pathname]);

  // Nobody stored; or the stored list lacks the project, which may be new to the person: wait for the server to say — or,
  // when it cannot be reached, say that rather than "no access".
  if (!user || (!project && !userFresh)) return <UserPending />;
  if (lost) return <PageSkeleton />;
  if (!project) return <NoSuchProject projectKey={projectKey} last={lastProjectIn(membership, user)} />;
  if (projectKey !== project.key) return <Navigate to={withProjectKey(pathname, orgSlug, project.key) + search} replace />;
  if (currentProjectId !== project.id) return <PageSkeleton />;
  return <Outlet />;
}

/**
 * The address names no project the person can open in the organization: one that does not exist, or one they were not
 * given. To a manager it may name one of theirs that is archived: they can restore it here, and the page opens. Until the
 * organization's list has answered, a manager's page waits rather than say the project does not exist.
 */
function NoSuchProject({ projectKey, last }: { projectKey: string; last: ProjectSummary | null }) {
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const orgSlug = useOrgSlug();
  const organizationLoading = useOrganization().isLoading;
  const projectsPage = useProjectsPage();
  const wanted = projectKey.toLowerCase();
  const { data: orgProjects, isLoading } = useOrgProjects(projectsPage);
  const theirs = orgProjects?.find((project) => project.key === wanted || project.id === wanted);
  // Live in the organization's list but not in the person's: theirs is older than the project — made or restored since, in
  // another tab say. Read again, the person has it, and the page opens.
  const stale = theirs !== undefined && theirs.status !== "ARCHIVED";
  useEffect(() => {
    if (stale) void readMe();
  }, [stale]);
  if (theirs?.status === "ARCHIVED") return <ArchivedProject project={theirs} />;
  if ((manager && organizationLoading) || isLoading || stale) return <PageSkeleton />;
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">This project does not exist or you have no access to it</h2>
      <p className="mt-2 text-sm text-gray-600">
        <span className="font-mono">{projectPath(orgSlug, projectKey)}</span> is not one of your projects.
      </p>
      <p className="mt-4 text-sm text-gray-700">
        {last ? (
          <>
            Open{" "}
            <Link to={projectPath(orgSlug, last.key)} className="font-medium text-blue-700 hover:text-blue-900">
              {last.name}
            </Link>
            , your last project, or{" "}
            <button
              type="button"
              onClick={() => useProjectSwitcher.getState().setOpen(true)}
              className="font-medium text-blue-700 hover:text-blue-900"
            >
              pick another one
            </button>
            .
          </>
        ) : (
          "You have no project here yet — ask a manager for access."
        )}
      </p>
    </div>
  );
}

/** A manager's archived project: when and by whom, and Restore — which opens the page once the person is read again. */
function ArchivedProject({ project }: { project: OrgProjectRow }) {
  const update = useUpdateProject();
  const orgSlug = useOrgSlug();
  const [error, setError] = useState<string | null>(null);
  const when = project.archivedAt
    ? new Date(project.archivedAt).toLocaleDateString(undefined, { month: "short", day: "numeric", year: "numeric" })
    : null;
  const restore = () =>
    update.mutate(
      { id: project.id, change: { archived: false } },
      { onError: (err) => setError(apiErrorMessage(err, `${project.name} was not restored.`)) },
    );
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">This project is archived</h2>
      <p className="mt-2 text-sm text-gray-600">
        {project.name} (<span className="font-mono">{projectPath(orgSlug, project.key)}</span>) was archived
        {when ? ` on ${when}` : ""}
        {project.archivedBy ? ` by ${project.archivedBy}` : ""}. Its tasks, repositories and settings are kept, and nobody can
        open it until it is restored.
      </p>
      <div className="mt-4 flex flex-wrap items-center gap-3">
        <button
          type="button"
          onClick={restore}
          disabled={update.isPending}
          className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {update.isPending ? "Restoring…" : "Restore it"}
        </button>
        <Link to={orgPath(orgSlug, "projects")} className="text-sm font-medium text-blue-700 hover:text-blue-900">
          All projects
        </Link>
      </div>
      {error && <p className="mt-3 whitespace-pre-line text-sm text-red-700">{error}</p>}
    </div>
  );
}
