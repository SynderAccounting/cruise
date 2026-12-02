import { Suspense, useEffect } from "react";
import { Navigate, NavLink, Outlet, useMatch, useNavigate, useSearchParams } from "react-router-dom";
import { Building2, FolderKanban, GitPullRequest, LayoutDashboard, ListChecks, MessageSquare, ScrollText, SlidersHorizontal, Users, UsersRound, type LucideIcon } from "lucide-react";
import { useQueryClient } from "@tanstack/react-query";
import { useAuth, useCurrentMembership } from "@/shared/hooks/useAuth";
import { readMe, stopReadingMe } from "@/shared/api/me";
import { providerOf } from "@/features/account/api";
import { displayName, initials } from "@/features/members/people";
import type { ProfileLocationState } from "@/features/users/profileParts";
import { ThemeSwitcher } from "@/shared/theme/ThemeSwitcher";
import { ToastContainer } from "@/shared/ui/ToastContainer";
import { PageSkeleton } from "@/shared/ui/Skeleton";
import { useSystemInfo } from "@/features/system/hooks";
import { homeMembership, lastProjectIn } from "@/features/projects/projects";
import { ProjectSwitcher } from "@/features/projects/ProjectSwitcher";
import { useProjectsPage } from "@/features/organization/hooks";
import { CHECKLIST_KEY, useChecklistProgress } from "@/features/organization/checklist";
import { ADMIN_ROUTES, orgPath, PROFILE_ROUTE, projectPath, type ProjectSection } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import { useOrgSettingsCommands, useSettingsCommands } from "@/features/settings/workspace/useSettingsCommands";
import { seesProjectSettings, settingsAccessOf } from "@/features/settings/workspace/useSettingsAccess";
import { DEMO_ROLE } from "@/shared/roles";
import { AppShell, type ShellNavGroup } from "./shell/AppShell";

/**
 * A project's pages: the project this tab works in, else — on the organization's pages — the person's last one there.
 * People is for the project's Leads and project managers, and the organization's managers; Settings for whoever may see
 * any of it.
 */
function projectItems(people: boolean, settings: boolean): { section: ProjectSection; label: string; icon: LucideIcon }[] {
  return [
    { section: "", label: "Dashboard", icon: LayoutDashboard },
    { section: "delivery", label: "Delivery", icon: GitPullRequest },
    { section: "chat", label: "Chat", icon: MessageSquare },
    { section: "audit", label: "Audit Log", icon: ScrollText },
    ...(people ? [{ section: "people" as const, label: "People", icon: UsersRound }] : []),
    // Settings: the project's settings, its prompts and the agents, each for whoever may see it — left out for whoever may see
    // none of them, as a Product Owner or somebody with no role; its address still says so. Own tokens are on My profile.
    ...(settings ? [{ section: "settings" as const, label: "Settings", icon: SlidersHorizontal }] : []),
  ];
}

/** Organization [org]'s own pages, under their heading — for its managers only. */
function organizationItems(org: string, projectsPage: boolean, checklist: { done: number; total: number } | null): { to: string; label: string; icon: LucideIcon }[] {
  return [
    // Reachable only while something is left to do; gone once the checklist is complete.
    ...(checklist ? [{ to: orgPath(org, "getStarted"), label: `Get started · ${checklist.done}/${checklist.total}`, icon: ListChecks }] : []),
    ...(projectsPage ? [{ to: orgPath(org, "projects"), label: "Projects", icon: FolderKanban }] : []),
    { to: orgPath(org, "members"), label: "Members", icon: Users },
    // Its library of skills is a section of it.
    { to: orgPath(org, "settings"), label: "Organization settings", icon: Building2 },
  ];
}

export function Layout() {
  const { user, logout, hasRole, currentProjectId } = useAuth();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [searchParams] = useSearchParams();
  const onProfile = useMatch(PROFILE_ROUTE) !== null;

  // Back from linking a service (`?signInMethods=github`, with `&linkError=…` when it failed): My profile opens on the
  // outcome, which it is handed, and the address loses the parameters. In place of the page: the page the address names
  // (`/`, which goes on to the last project) would otherwise go elsewhere first.
  const linkedProvider = providerOf(searchParams.get("signInMethods"));
  const linkReturn: ProfileLocationState | null = linkedProvider
    ? { linkResult: { provider: linkedProvider, error: searchParams.get("linkError") ?? undefined } }
    : null;
  // The organization this tab works in; outside one's pages (a page not found, say), the person's last one.
  const navMembership = useCurrentMembership() ?? homeMembership(user) ?? undefined;
  const navSlug = navMembership?.slug ?? "";
  const navProject = navMembership?.projects.find((project) => project.id === currentProjectId) ?? lastProjectIn(navMembership, user);
  const projectsPage = useProjectsPage();
  const checklist = useChecklistProgress();
  // The search finds the settings of the project the server is working in — the one whose settings it would answer with.
  const settingsCommands = useSettingsCommands(navProject && navProject.id === currentProjectId ? navProject.key : undefined);
  // On Organization settings the search finds that page's settings too.
  const orgSettingsCommands = useOrgSettingsCommands();

  // Roles and projects change on the server (an ADMIN became a MANAGER, a project was added): read them on every start,
  // not only at sign-in — and while the server cannot answer (a deploy restarts it), again until it does. A page under
  // /p/ names its project by then; any other gets the person's last project.
  useEffect(() => {
    void readMe();
    return stopReadingMe;
  }, []);

  const handleLogout = () => {
    // The checklist is keyed by organization and person already, but a sign-out clears it outright too: nothing of one
    // account's progress should linger in the cache for the next one to sign in, in this same tab, to stumble on.
    queryClient.removeQueries({ queryKey: CHECKLIST_KEY });
    logout();
    navigate("/login");
  };

  const groups: ShellNavGroup[] = [
    ...(navProject
      ? [
          {
            items: projectItems(
              navMembership?.manager === true || navProject.roles.includes("PROJECT_MANAGER") || navProject.roles.includes("LEAD"),
              seesProjectSettings(settingsAccessOf(navMembership?.manager === true, navProject.roles, hasRole(DEMO_ROLE))),
            ).map((item) => ({
              to: projectPath(navSlug, navProject.key, item.section),
              label: item.label,
              icon: item.icon,
              end: item.section === "",
            })),
          },
        ]
      : []),
    ...(navMembership?.manager ? [{ heading: "Organization", items: organizationItems(navSlug, projectsPage, checklist) }] : []),
  ];

  return (
    <AppShell
      groups={groups}
      title={onProfile ? "My profile" : navMembership ? (navProject ? `${navMembership.name} / ${navProject.name}` : navMembership.name) : "Cruise"}
      header={<ProjectSwitcher />}
      commands={[orgSettingsCommands, settingsCommands].filter((source) => source !== undefined)}
      footer={
        <>
          {/* The way into your own account: name, role, the GitHub tokens your tasks run under, sign-in, organizations. */}
          {user && (
            <NavLink
              to={PROFILE_ROUTE}
              title="My profile"
              className={({ isActive }) =>
                cn(
                  "-mx-2 mb-2 flex min-h-11 items-center gap-2.5 rounded-lg px-2 py-1.5 transition-colors",
                  isActive ? "bg-accent-soft" : "hover:bg-gray-100",
                )
              }
            >
              <span aria-hidden="true" className="grid h-7 w-7 shrink-0 place-items-center rounded-full bg-blue-100 text-xs font-semibold text-blue-700">
                {initials(user)}
              </span>
              <span className="flex min-w-0 flex-col">
                <span className="truncate text-[13px] font-semibold text-gray-900">{displayName(user)}</span>
                {displayName(user) !== user.email && <span className="truncate text-xs text-gray-500">{user.email}</span>}
              </span>
            </NavLink>
          )}
          <button onClick={handleLogout} className="text-xs text-gray-500 hover:text-red-700 transition-colors">
            Sign out
          </button>
          {hasRole("ADMIN") && (
            <NavLink to={ADMIN_ROUTES.organizations} className="ml-3 text-xs text-gray-500 hover:text-blue-700 transition-colors">
              Platform admin
            </NavLink>
          )}
          <ThemeSwitcher className="mt-3" />
          <BackendInfoLine />
        </>
      }
      overlays={<ToastContainer />}
    >
      {/* The sidebar stays while a page's code downloads. */}
      <Suspense fallback={<PageSkeleton />}>
        {linkReturn ? <Navigate to={PROFILE_ROUTE} replace state={linkReturn} /> : <Outlet />}
      </Suspense>
    </AppShell>
  );
}

/** "v{version} up N" line in the sidebar footer: the running version, and how long ago the backend started — a restart
 *  (which aborts running agent sessions until the reconciler resumes them) shows. Details (exact time, build) on hover. */
function BackendInfoLine() {
  const { data: info } = useSystemInfo();
  if (!info) return null;

  const started = new Date(info.startedAt);
  const diffSec = Math.max(0, Math.round((Date.now() - started.getTime()) / 1000));
  const rel =
    diffSec < 60 ? `${diffSec}s`
    : diffSec < 3600 ? `${Math.round(diffSec / 60)} min`
    : diffSec < 86400 ? `${Math.round(diffSec / 3600)} h`
    : `${Math.round(diffSec / 86400)} d`;
  const details = [
    `Backend started ${started.toLocaleString()}`,
    info.version ? `v${info.version}` : null,
    info.builtAt ? `built ${new Date(info.builtAt).toLocaleString()}` : null,
  ].filter(Boolean).join(" · ");

  return (
    <div className="mt-2 text-[11px] text-gray-400" title={details}>
      {info.version ? `v${info.version}` : "backend"} up {rel}
      <span className="text-gray-300"> · since {started.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}</span>
    </div>
  );
}
