import { useEffect, useRef, useState } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { Check, ChevronsUpDown, LayoutGrid, Mail, Plus, Search } from "lucide-react";
import { useProjectsPage } from "@/features/organization/hooks";
import { statusLabel } from "@/features/organization/status";
import { useAuth, useCurrentMembership } from "@/shared/hooks/useAuth";
import { ORG_ROLE_LABELS } from "@/shared/roles";
import { ACCOUNT_ROUTES, orgHomePath, orgPath, switchedPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import { useOrgProjects } from "./hooks";
import { NewProjectDialog } from "./NewProjectDialog";
import { homeMembership, initialOf, lastProjectIn, membershipBySlug, membershipsOf } from "./projects";
import { useProjectSwitcher } from "./switcherState";

/** The organization a path names, `/o/{slug}/…`, as typed; undefined for a path outside an organization's pages. */
function slugInPath(pathname: string): string | undefined {
  const slug = /^\/o\/([^/]+)/.exec(pathname)?.[1];
  return slug === undefined ? undefined : decodeURIComponent(slug);
}

/**
 * Switcher-B, under the logo: a full-width button with the organization and the project this tab works in (on an
 * organization's page, the person's last project there). Its panel holds, top to bottom, the person's organizations —
 * picking one opens the project they opened last in it — then "Create organization" and "Invitations (n)" when they have
 * either, and the projects of the tab's organization: picking one opens the same page in it (a task's card opens the
 * other project's list). The search field finds organizations and projects by name, slug or key. The button opens the
 * panel with Enter or Space, Esc closes it, the arrows move through it. For a manager, once the server has the Projects
 * page, the projects end with "All projects" and "New project", and the ones with no task yet are marked "New".
 */
export function ProjectSwitcher() {
  const user = useAuth((s) => s.user);
  const scoped = useCurrentMembership();
  const currentProjectId = useAuth((s) => s.currentProjectId);
  const open = useProjectSwitcher((s) => s.open);
  const setOpen = useProjectSwitcher((s) => s.setOpen);
  const [query, setQuery] = useState("");
  const [creating, setCreating] = useState(false);
  const projectsPage = useProjectsPage();
  // The managers' list says which projects are new: read when the list opens, and kept as long as any other query.
  const fresh = new Set((useOrgProjects(open && projectsPage).data ?? []).filter((p) => p.status === "NEW").map((p) => p.id));
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const rootRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const searchRef = useRef<HTMLInputElement>(null);
  const panelRef = useRef<HTMLDivElement>(null);

  // Opened, the panel starts unfiltered with the search field ready to type in.
  useEffect(() => {
    if (!open) return;
    setQuery("");
    searchRef.current?.focus();
  }, [open]);

  // A click anywhere else closes it, and so does leaving the page.
  useEffect(() => {
    if (!open) return;
    const away = (event: MouseEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", away);
    return () => document.removeEventListener("mousedown", away);
  }, [open, setOpen]);
  useEffect(() => setOpen(false), [pathname, setOpen]);

  const organizations = membershipsOf(user);
  if (!user || organizations.length === 0) return null;
  // The tab's organization; on the page of one that is not active, that one; elsewhere, the person's last.
  const slug = slugInPath(pathname);
  const membership = scoped ?? (slug ? membershipBySlug(user, slug) : undefined) ?? homeMembership(user) ?? organizations[0];
  const projects = membership.projects;
  const current = projects.find((project) => project.id === currentProjectId) ?? lastProjectIn(membership, user);
  const invitations = user.invitations ?? [];
  const wanted = query.trim().toLowerCase();
  const shownOrganizations = organizations.filter(
    (organization) => !wanted || organization.name.toLowerCase().includes(wanted) || organization.slug.toLowerCase().includes(wanted),
  );
  const shown = projects.filter((project) => !wanted || project.name.toLowerCase().includes(wanted) || project.key.toLowerCase().includes(wanted));

  const close = () => {
    setOpen(false);
    buttonRef.current?.focus();
  };
  // Every row of the panel, in order: the arrows go through all of them.
  const items = () => Array.from(panelRef.current?.querySelectorAll<HTMLElement>("[data-switcher-item]") ?? []);
  const step = (event: React.KeyboardEvent<HTMLElement>) => {
    const all = items();
    const at = all.indexOf(event.currentTarget);
    if (event.key === "ArrowDown") {
      event.preventDefault();
      all[Math.min(at + 1, all.length - 1)]?.focus();
    } else if (event.key === "ArrowUp") {
      event.preventDefault();
      if (at <= 0) searchRef.current?.focus();
      else all[at - 1]?.focus();
    }
  };
  // Enter in the search field opens what it found first: a project of this organization, else an organization.
  const openFirst = () => {
    const project = shown[0];
    const organization = shownOrganizations[0];
    if (project) {
      // As a click: the project already open stays as it is — a task's card stays open — and the panel closes.
      if (project.id === currentProjectId) close();
      else {
        setOpen(false);
        navigate(switchedPath(pathname, membership.slug, project.key));
      }
    } else if (organization) {
      if (organization.id === membership.id) close();
      else {
        setOpen(false);
        navigate(orgHomePath(organization.slug));
      }
    }
  };

  return (
    <div ref={rootRef} className="relative mt-5">
      <button
        ref={buttonRef}
        type="button"
        aria-haspopup="dialog"
        aria-expanded={open}
        aria-controls="project-switcher"
        title={current ? `${membership.name} / ${current.name}` : membership.name}
        onClick={() => setOpen(!open)}
        className="flex h-10 w-full items-center gap-2.5 rounded-lg border border-gray-300 bg-gray-100 pl-[7px] pr-2.5 text-left text-sm text-gray-900 hover:bg-gray-200/60"
      >
        <ProjectInitial name={current?.name ?? membership.name} tone="button" />
        <span className="flex min-w-0 flex-1 items-center gap-1">
          <span className={cn("min-w-0 truncate", current ? "max-w-[50%] shrink-0 font-medium text-gray-600" : "font-semibold")}>{membership.name}</span>
          {current && (
            <>
              <span aria-hidden="true" className="shrink-0 text-gray-400">
                /
              </span>
              <span className="min-w-0 flex-1 truncate font-semibold">{current.name}</span>
            </>
          )}
        </span>
        <ChevronsUpDown className="h-4 w-4 shrink-0 text-gray-600" aria-hidden="true" />
      </button>
      {open && (
        <div
          ref={panelRef}
          id="project-switcher"
          role="dialog"
          aria-label="Switch organization or project"
          onKeyDown={(event) => {
            if (event.key === "Escape") close();
          }}
          className="absolute -left-2 top-12 z-20 w-56 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-[0_10px_30px_rgba(17,24,39,0.12)]"
        >
          <label className="relative block">
            <Search className="pointer-events-none absolute left-2.5 top-2.5 h-4 w-4 text-gray-500" aria-hidden="true" />
            <input
              ref={searchRef}
              type="search"
              aria-label="Find an organization or a project"
              placeholder="Find"
              autoComplete="off"
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === "ArrowDown") {
                  event.preventDefault();
                  items()[0]?.focus();
                } else if (event.key === "Enter") {
                  event.preventDefault();
                  openFirst();
                }
              }}
              className="h-9 w-full rounded-lg border border-gray-300 bg-surface pl-[34px] pr-2.5 text-[13px] text-gray-900 outline-none focus:border-blue-500 focus:ring-[3px] focus:ring-blue-500/20"
            />
          </label>

          <p id="org-switcher-heading" className="mx-2 mb-1 mt-2.5 text-xs font-semibold text-gray-500">
            Organizations
          </p>
          {shownOrganizations.length === 0 ? (
            <p className="px-2 py-1.5 text-[13px] text-gray-500">No organization matches</p>
          ) : (
            <ul aria-labelledby="org-switcher-heading" className="max-h-40 overflow-y-auto">
              {shownOrganizations.map((organization) => {
                const active = organization.id === membership.id;
                return (
                  <li key={organization.id}>
                    <Link
                      data-switcher-item
                      to={orgHomePath(organization.slug)}
                      aria-current={active ? "true" : undefined}
                      onClick={(event) => {
                        // The organization already open stays as it is: the panel only closes.
                        if (active) event.preventDefault();
                        setOpen(false);
                      }}
                      onKeyDown={step}
                      className={cn(
                        "flex items-center gap-2.5 rounded-lg px-2 py-1.5 text-gray-900 outline-none hover:bg-gray-50 focus-visible:ring-2 focus-visible:ring-blue-500",
                        active && "bg-blue-50 hover:bg-blue-50",
                      )}
                    >
                      <ProjectInitial name={organization.name} tone={active ? "active" : "item"} />
                      <span className="flex min-w-0 flex-1 flex-col leading-[1.35]">
                        <span className={cn("truncate text-sm", active ? "font-semibold text-blue-700" : "font-medium")}>{organization.name}</span>
                        {(organization.manager || organization.status !== "ACTIVE") && (
                          <span className="truncate text-xs text-gray-600">
                            {[organization.manager ? ORG_ROLE_LABELS.MANAGER : null, organization.status !== "ACTIVE" ? statusLabel(organization.status) : null]
                              .filter(Boolean)
                              .join(" · ")}
                          </span>
                        )}
                      </span>
                      {active && <Check className="h-4 w-4 shrink-0 text-blue-700" aria-hidden="true" />}
                    </Link>
                  </li>
                );
              })}
            </ul>
          )}
          {user.canCreateOrganization && (
            <Link
              data-switcher-item
              to={ACCOUNT_ROUTES.newOrganization}
              onClick={() => setOpen(false)}
              onKeyDown={step}
              className="flex items-center gap-2.5 rounded-lg px-2 py-[7px] text-sm font-medium text-gray-700 outline-none hover:bg-gray-50 focus-visible:ring-2 focus-visible:ring-blue-500"
            >
              <Plus className="mx-1 h-4 w-4 text-gray-600" aria-hidden="true" />
              Create organization
            </Link>
          )}
          {invitations.length > 0 && (
            <Link
              data-switcher-item
              to={ACCOUNT_ROUTES.welcome}
              onClick={() => setOpen(false)}
              onKeyDown={step}
              className="flex items-center gap-2.5 rounded-lg px-2 py-[7px] text-sm font-medium text-gray-700 outline-none hover:bg-gray-50 focus-visible:ring-2 focus-visible:ring-blue-500"
            >
              <Mail className="mx-1 h-4 w-4 text-gray-600" aria-hidden="true" />
              <span className="min-w-0 flex-1 truncate">Invitations ({invitations.length})</span>
              <span aria-hidden="true" className="h-2 w-2 shrink-0 rounded-full bg-blue-600" />
            </Link>
          )}

          <div role="separator" className="mx-0.5 my-1.5 h-px bg-gray-200" />
          <p id="project-switcher-heading" className="mx-2 mb-1 mt-1 truncate text-xs font-semibold text-gray-500">
            Projects of {membership.name}
          </p>
          {shown.length === 0 ? (
            <p className="px-2 py-1.5 text-[13px] text-gray-500">{projects.length === 0 ? "No project here yet" : "No project matches"}</p>
          ) : (
            <ul aria-labelledby="project-switcher-heading" className="max-h-72 overflow-y-auto">
              {shown.map((project) => {
                // The project this tab has open; on an organization's page none is, and the one marked — the
                // person's last there, as on the button — opens like any other.
                const isOpen = project.id === currentProjectId;
                const active = project.id === current?.id;
                return (
                  <li key={project.id}>
                    <Link
                      data-switcher-item
                      to={switchedPath(pathname, membership.slug, project.key)}
                      aria-current={isOpen ? "true" : undefined}
                      onClick={(event) => {
                        // The project already open stays as it is: the panel only closes.
                        if (isOpen) event.preventDefault();
                        setOpen(false);
                      }}
                      onKeyDown={step}
                      className={cn(
                        "flex items-center gap-2.5 rounded-lg px-2 py-1.5 text-gray-900 outline-none hover:bg-gray-50 focus-visible:ring-2 focus-visible:ring-blue-500",
                        active && "bg-blue-50 hover:bg-blue-50",
                      )}
                    >
                      <ProjectInitial name={project.name} tone={active ? "active" : "item"} />
                      <span className="flex min-w-0 flex-1 flex-col leading-[1.35]">
                        <span className="flex min-w-0 items-center gap-1.5">
                          <span className={cn("truncate text-sm", active ? "font-semibold text-blue-700" : "font-medium")}>{project.name}</span>
                          {fresh.has(project.id) && (
                            <span className="shrink-0 rounded-full bg-blue-50 px-1.5 text-xs font-semibold leading-[18px] text-blue-700">New</span>
                          )}
                        </span>
                        <span className="truncate font-mono text-xs text-gray-600">{project.key}</span>
                      </span>
                      {active && <Check className="h-4 w-4 shrink-0 text-blue-700" aria-hidden="true" />}
                    </Link>
                  </li>
                );
              })}
            </ul>
          )}
          {projectsPage && membership.id === scoped?.id && (
            <>
              <div role="separator" className="mx-0.5 my-1.5 h-px bg-gray-200" />
              <Link
                data-switcher-item
                to={orgPath(membership.slug, "projects")}
                onClick={() => setOpen(false)}
                onKeyDown={step}
                className="flex items-center gap-2.5 rounded-lg px-2 py-[7px] text-sm font-medium text-gray-700 outline-none hover:bg-gray-50 focus-visible:ring-2 focus-visible:ring-blue-500"
              >
                <LayoutGrid className="mx-1 h-4 w-4 text-gray-600" aria-hidden="true" />
                All projects
              </Link>
              <button
                data-switcher-item
                type="button"
                onClick={() => {
                  setOpen(false);
                  setCreating(true);
                }}
                onKeyDown={step}
                className="flex w-full items-center gap-2.5 rounded-lg px-2 py-[7px] text-left text-sm font-medium text-gray-700 outline-none hover:bg-gray-50 focus-visible:ring-2 focus-visible:ring-blue-500"
              >
                <Plus className="mx-1 h-4 w-4 text-gray-600" aria-hidden="true" />
                New project
              </button>
            </>
          )}
        </div>
      )}
      {creating && <NewProjectDialog onClose={() => setCreating(false)} />}
    </div>
  );
}

const INITIAL_TONES = {
  button: "border border-gray-200 bg-surface text-gray-700",
  active: "border border-blue-200 bg-surface text-blue-700",
  item: "bg-gray-100 text-gray-700",
} as const;

/** A project's or an organization's letter in its little box: on the button, on the one open in the list, on any other. */
function ProjectInitial({ name, tone }: { name: string; tone: keyof typeof INITIAL_TONES }) {
  return (
    <span aria-hidden="true" className={cn("grid h-6 w-6 shrink-0 place-items-center rounded-md text-xs font-bold", INITIAL_TONES[tone])}>
      {initialOf(name)}
    </span>
  );
}
