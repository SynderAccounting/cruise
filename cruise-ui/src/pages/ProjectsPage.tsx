import { useRef, useState } from "react";
import { Link } from "react-router-dom";
import axios from "axios";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { Archive, ArrowRight, FlaskConical, MoreHorizontal, PencilLine, Plus } from "lucide-react";
import type { OrgProjectRow } from "@/features/projects/api";
import { useOrgProjects, useUpdateProject } from "@/features/projects/hooks";
import { NewProjectDialog } from "@/features/projects/NewProjectDialog";
import { useOrganization, useProjectsPage } from "@/features/organization/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { useToast } from "@/shared/hooks/useToast";
import { projectPath } from "@/shared/routes";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { TableSkeleton } from "@/shared/ui/Skeleton";
import { cn } from "@/shared/ui/utils";

/** "Jun 4, 2026". */
function formatDate(iso: string | null): string {
  return iso ? new Date(iso).toLocaleDateString(undefined, { month: "short", day: "numeric", year: "numeric" }) : "—";
}

/** "Jun 4" this year, "Jun 2025" before: a card's narrow cell. */
function shortDate(iso: string | null): string {
  if (!iso) return "—";
  const date = new Date(iso);
  return date.getFullYear() === new Date().getFullYear()
    ? date.toLocaleDateString(undefined, { month: "short", day: "numeric" })
    : date.toLocaleDateString(undefined, { month: "short", year: "numeric" });
}

/**
 * Projects (Projects-A): the organization's projects, each with its people, its tasks in progress and its state, and the
 * archived ones below with Restore. A table where the page is at least 56rem wide, a card per project where it is not (a
 * phone, a tablet). Rename and Archive sit in each project's ⋯ — a sheet from the bottom on a phone. New project makes one;
 * Archive asks first, and the server's refusal — sessions still running, the last project — is shown as it words it. Its
 * managers only: the API answers anyone else 403.
 */
export function ProjectsPage() {
  const allowed = useProjectsPage();
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const { data: organization, isLoading: organizationLoading } = useOrganization();
  // Whether this server has the page is the organization's to say: a manager waits for it rather than being turned away.
  const deciding = manager && organizationLoading;
  const { data, isLoading, error, refetch } = useOrgProjects(allowed);
  const [creating, setCreating] = useState(false);
  // Each with the ⋯ it came from: the focus goes back there when the dialog closes.
  const [renaming, setRenaming] = useState<Picked | null>(null);
  const [archiving, setArchiving] = useState<Picked | null>(null);
  const refused = !allowed || (axios.isAxiosError(error) && error.response?.status === 403);
  const live = (data ?? []).filter((project) => project.status !== "ARCHIVED");
  const archived = (data ?? []).filter((project) => project.status === "ARCHIVED");

  return (
    <div className="@container max-w-6xl space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-2xl font-bold text-gray-900">Projects</h1>
          <p className="mt-1 text-sm text-gray-600">
            Projects in {organization?.name ?? "your organization"}. Each one has its own tasks, people and settings.
          </p>
        </div>
        {!refused && (
          <button
            type="button"
            onClick={() => setCreating(true)}
            className="inline-flex h-11 items-center gap-2 rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 tablet:h-10 dark:hover:bg-blue-500"
          >
            <Plus className="h-4 w-4" aria-hidden="true" />
            New project
          </button>
        )}
      </div>

      {deciding ? (
        <TableSkeleton rows={3} cols={6} />
      ) : refused ? (
        <p className="text-sm text-gray-600">Only the organization's managers see this page.</p>
      ) : isLoading ? (
        <TableSkeleton rows={3} cols={6} />
      ) : error ? (
        <p className="rounded-xl border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">
          Could not load the projects —{" "}
          <button type="button" onClick={() => refetch()} className="font-medium text-blue-700 hover:text-blue-900">
            retry
          </button>
        </p>
      ) : (
        <>
          {/* Narrow: a card per project. */}
          <ul aria-label={`Projects in ${organization?.name ?? "your organization"}`} className="flex flex-col gap-3 @[56rem]:hidden">
            {live.map((project) => (
              <li key={project.id}>
                <ProjectCard project={project} onRename={(from) => setRenaming({ project, from })} onArchive={(from) => setArchiving({ project, from })} />
              </li>
            ))}
          </ul>
          <div className="relative hidden overflow-x-auto rounded-xl border border-gray-200 bg-surface @[56rem]:block">
            <table className="w-full border-collapse text-sm">
              <caption className="sr-only">Projects in {organization?.name ?? "your organization"}</caption>
              <thead>
                <tr className="bg-gray-50 text-left text-[13px] font-medium text-gray-600">
                  <th scope="col" className="py-3 pl-5 pr-3 font-medium">Project</th>
                  <th scope="col" className="p-3 font-medium">Key</th>
                  <th scope="col" className="p-3 font-medium">Members</th>
                  <th scope="col" className="p-3 font-medium">Tasks in progress</th>
                  <th scope="col" className="p-3 font-medium">Created</th>
                  <th scope="col" className="p-3 font-medium">Status</th>
                  <th scope="col" className="py-3 pl-3 pr-5 text-right font-medium">
                    <span className="sr-only">Actions</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {live.map((project) => (
                  <ProjectRow
                    key={project.id}
                    project={project}
                    onRename={(from) => setRenaming({ project, from })}
                    onArchive={(from) => setArchiving({ project, from })}
                  />
                ))}
              </tbody>
            </table>
          </div>
          <ArchivedSection projects={archived} />
        </>
      )}

      {creating && <NewProjectDialog onClose={() => setCreating(false)} />}
      {renaming && <RenameDialog project={renaming.project} returnFocus={renaming.from} onClose={() => setRenaming(null)} />}
      {archiving && <ArchiveDialog project={archiving.project} returnFocus={archiving.from} onClose={() => setArchiving(null)} />}
    </div>
  );
}

interface Picked {
  project: OrgProjectRow;
  from: HTMLElement | null;
}

/** Rename or Archive asked from a project's ⋯ ([from]). */
type MenuPick = (from: HTMLElement | null) => void;

const ACTION = "inline-flex h-8 items-center gap-1.5 rounded-lg px-2.5 text-[13px] font-medium";
const OUTLINE = "border border-gray-300 bg-surface text-gray-700 hover:bg-gray-50";

function StatusChip({ project }: { project: OrgProjectRow }) {
  return (
    <span
      className={cn(
        "inline-flex shrink-0 rounded-full px-2 py-0.5 text-xs font-semibold",
        project.status === "NEW" ? "bg-blue-50 text-blue-700" : "bg-emerald-50 text-emerald-700",
      )}
    >
      {project.status === "NEW" ? "New" : "Active"}
    </span>
  );
}

/** The project's directory the server could not prepare. A path breaks anywhere: unbroken, it would widen the row. */
function DirectoryProblem({ project }: { project: OrgProjectRow }) {
  if (!project.directoryProblem) return null;
  return <span className="mt-0.5 block text-xs font-normal text-amber-700 wrap-anywhere">{project.directoryProblem}</span>;
}

/** Whether the organization has QA: only then has a project a QA switch of its own. */
function useOrganizationQa(): boolean {
  return useOrganization().data?.capabilities.qa ?? false;
}

/** "QA off" beside a project QA was switched off for, in an organization that has QA. */
function QaOffChip({ project }: { project: OrgProjectRow }) {
  const organizationQa = useOrganizationQa();
  if (!organizationQa || project.qaEnabled !== false) return null;
  return <span className="ml-2 rounded-md bg-gray-100 px-1.5 py-0.5 align-middle text-[11px] font-medium text-gray-600">QA off</span>;
}

/**
 * Switches QA off for a project, or lets it follow its organization again — offered only where the organization has QA.
 * The server refuses to switch it off while a task of the project is being tested: its sentence is shown.
 */
function useProjectQaSwitch(project: OrgProjectRow): { label: string; run: () => void } | null {
  const organizationQa = useOrganizationQa();
  const update = useUpdateProject();
  if (!organizationQa) return null;
  const on = project.qaEnabled !== false;
  return {
    label: on ? "Switch QA off" : "Switch QA on",
    run: () =>
      update.mutate(
        { id: project.id, change: { qa: !on } },
        {
          onSuccess: () => useToast.getState().add({ type: "success", title: project.name, message: on ? "QA is off for this project: its tasks end at Review." : "QA follows the organization again." }),
          onError: (error) => useToast.getState().add({ type: "error", title: "Not changed", message: apiErrorMessage(error, "Could not change QA") }),
        },
      ),
  };
}

function ProjectRow({ project, onRename, onArchive }: { project: OrgProjectRow; onRename: MenuPick; onArchive: MenuPick }) {
  const orgSlug = useOrgSlug();
  return (
    <tr className="border-t border-gray-100">
      <th scope="row" className="py-3.5 pl-5 pr-3 text-left font-semibold">
        <Link to={projectPath(orgSlug, project.key, "delivery")} className="text-gray-900 hover:text-blue-800">
          {project.name}
        </Link>
        <QaOffChip project={project} />
        <DirectoryProblem project={project} />
      </th>
      <td className="whitespace-nowrap p-3">
        <code className="rounded-md bg-gray-100 px-1.5 py-0.5 font-mono text-[13px] text-gray-700">{project.key}</code>
      </td>
      <td className="p-3 text-gray-700">{project.members}</td>
      <td className="p-3 text-gray-700">{project.tasksInProgress}</td>
      <td className="whitespace-nowrap p-3 text-gray-600">{formatDate(project.createdAt)}</td>
      <td className="p-3">
        <StatusChip project={project} />
      </td>
      <td className="whitespace-nowrap py-2.5 pl-3 pr-5 text-right">
        <span className="inline-flex items-center gap-1.5">
          <Link to={projectPath(orgSlug, project.key, "delivery")} aria-label={`Open ${project.name}`} className={cn(ACTION, OUTLINE)}>
            Open
          </Link>
          <Link to={projectPath(orgSlug, project.key, "settings")} aria-label={`${project.name} settings`} className={cn(ACTION, OUTLINE)}>
            Settings
          </Link>
          <ProjectMenu project={project} onRename={onRename} onArchive={onArchive} />
        </span>
      </td>
    </tr>
  );
}

/** A project as a card, where the page is too narrow for the table: its numbers, then Open, Settings and ⋯. */
function ProjectCard({ project, onRename, onArchive }: { project: OrgProjectRow; onRename: MenuPick; onArchive: MenuPick }) {
  const orgSlug = useOrgSlug();
  const stats: [string, string][] = [
    [String(project.members), project.members === 1 ? "member" : "members"],
    [String(project.tasksInProgress), "in progress"],
    [shortDate(project.createdAt), "created"],
  ];
  return (
    <article aria-label={project.name} className="flex flex-col gap-3 rounded-xl border border-gray-200 bg-surface px-4 py-3.5">
      <div className="flex items-center gap-2.5">
        <Link to={projectPath(orgSlug, project.key, "delivery")} className="min-w-0 flex-1 truncate text-base font-semibold text-gray-900 hover:text-blue-800">
          {project.name}
        </Link>
        <QaOffChip project={project} />
        <StatusChip project={project} />
      </div>
      <div>
        <code className="rounded-md bg-gray-100 px-1.5 py-0.5 font-mono text-[13px] text-gray-700">{project.key}</code>
        <DirectoryProblem project={project} />
      </div>
      <dl className="grid grid-cols-3 gap-2">
        {stats.map(([value, label]) => (
          <div key={label} className="flex min-w-0 flex-col-reverse gap-0.5 rounded-lg bg-gray-50 px-2.5 py-2">
            <dt className="text-xs text-gray-600">{label}</dt>
            <dd className="truncate text-[15px] font-semibold tabular-nums text-gray-900">{value}</dd>
          </div>
        ))}
      </dl>
      <div className="flex gap-2">
        <Link
          to={projectPath(orgSlug, project.key, "delivery")}
          aria-label={`Open ${project.name}`}
          className="inline-flex h-11 flex-1 items-center justify-center gap-1.5 rounded-lg bg-blue-600 px-3 text-sm font-semibold text-white hover:bg-blue-700 dark:hover:bg-blue-500"
        >
          Open <ArrowRight className="h-4 w-4" aria-hidden="true" />
        </Link>
        <Link
          to={projectPath(orgSlug, project.key, "settings")}
          aria-label={`${project.name} settings`}
          className={cn("inline-flex h-11 flex-1 items-center justify-center rounded-lg px-3 text-sm font-medium", OUTLINE)}
        >
          Settings
        </Link>
        <ProjectMenu project={project} onRename={onRename} onArchive={onArchive} large />
      </div>
    </article>
  );
}

/** A project's ⋯: Rename, the QA switch where the organization has QA, and Archive — a menu on a computer, a sheet from the bottom on a phone. */
function ProjectMenu({ project, onRename, onArchive, large = false }: { project: OrgProjectRow; onRename: MenuPick; onArchive: MenuPick; large?: boolean }) {
  const phone = useShellMode() === "phone";
  const [sheet, setSheet] = useState(false);
  const button = useRef<HTMLButtonElement>(null);
  const qa = useProjectQaSwitch(project);
  // The dialog opens once the menu (or the sheet) is gone and has given the focus back to ⋯: opened at once, it would
  // have its focus taken by that late hand-back.
  const later = (action: MenuPick) => requestAnimationFrame(() => setTimeout(() => action(button.current), 0));
  const trigger = (
    <button
      ref={button}
      type="button"
      aria-label={`More actions for ${project.name}`}
      onClick={phone ? () => setSheet(true) : undefined}
      className={cn(
        "grid shrink-0 place-items-center rounded-lg text-gray-600 hover:bg-gray-100 hover:text-gray-900 data-[state=open]:bg-gray-100",
        large ? cn("h-11 w-11", OUTLINE) : "h-8 w-8",
      )}
    >
      <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
    </button>
  );
  if (phone) {
    const pick = (action: MenuPick) => () => {
      setSheet(false);
      later(action);
    };
    return (
      <>
        {trigger}
        {sheet && (
          <ResponsiveDialog title={project.name} onClose={() => setSheet(false)}>
            <div className="flex flex-col gap-2">
              <button type="button" onClick={pick(onRename)} className={cn("flex h-12 items-center gap-3 rounded-lg px-4 text-sm font-medium", OUTLINE)}>
                <PencilLine className="h-4 w-4 text-gray-500" aria-hidden="true" /> Rename
              </button>
              {qa && (
                <button
                  type="button"
                  onClick={() => {
                    setSheet(false);
                    qa.run();
                  }}
                  className={cn("flex h-12 items-center gap-3 rounded-lg px-4 text-sm font-medium", OUTLINE)}
                >
                  <FlaskConical className="h-4 w-4 text-gray-500" aria-hidden="true" /> {qa.label}
                </button>
              )}
              <button type="button" onClick={pick(onArchive)} className={cn("flex h-12 items-center gap-3 rounded-lg px-4 text-sm font-medium", OUTLINE)}>
                <Archive className="h-4 w-4 text-gray-500" aria-hidden="true" /> Archive…
              </button>
            </div>
          </ResponsiveDialog>
        )}
      </>
    );
  }
  const item = "flex h-9 cursor-default select-none items-center gap-2.5 rounded-md px-2 text-[13px] text-gray-800 outline-none data-[highlighted]:bg-gray-100";
  return (
    <DropdownMenu.Root>
      <DropdownMenu.Trigger asChild>{trigger}</DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        <DropdownMenu.Content align="end" sideOffset={6} collisionPadding={8} className="z-50 w-48 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg">
          <DropdownMenu.Item className={item} onSelect={() => later(onRename)}>
            <PencilLine className="h-4 w-4 text-gray-500" aria-hidden="true" /> Rename
          </DropdownMenu.Item>
          {qa && (
            <DropdownMenu.Item className={item} onSelect={qa.run}>
              <FlaskConical className="h-4 w-4 text-gray-500" aria-hidden="true" /> {qa.label}
            </DropdownMenu.Item>
          )}
          <DropdownMenu.Item className={item} onSelect={() => later(onArchive)}>
            <Archive className="h-4 w-4 text-gray-500" aria-hidden="true" /> Archive…
          </DropdownMenu.Item>
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  );
}

/** The archived projects, each with who archived it and when, and Restore; or why the list is empty. */
function ArchivedSection({ projects }: { projects: OrgProjectRow[] }) {
  const update = useUpdateProject();
  const restore = (project: OrgProjectRow) =>
    update.mutate(
      { id: project.id, change: { archived: false } },
      {
        onSuccess: () => useToast.getState().add({ type: "success", title: "Project restored", message: project.name }),
        onError: (err) =>
          useToast.getState().add({ type: "error", title: "Could not restore", message: apiErrorMessage(err, `${project.name} was not restored.`) }),
      },
    );
  return (
    <section aria-labelledby="projects-archived" className="pt-4">
      <div className="flex items-center gap-2">
        <h2 id="projects-archived" className="text-base font-semibold text-gray-900">
          Archived
        </h2>
        <span className="rounded-full bg-gray-100 px-2 text-xs font-semibold leading-5 text-gray-700">{projects.length}</span>
      </div>
      {projects.length === 0 ? (
        <div className="mt-3 flex items-center gap-3.5 rounded-xl border border-dashed border-gray-300 bg-surface px-4 py-5 tablet:px-6">
          <span aria-hidden="true" className="grid h-9 w-9 shrink-0 place-items-center rounded-full bg-gray-100 text-gray-500">
            <Archive className="h-[18px] w-[18px]" />
          </span>
          <div className="min-w-0">
            <p className="text-sm font-medium text-gray-700">No archived projects</p>
            <p className="mt-0.5 text-[13px] text-gray-500">Archived projects appear here, where you can restore them.</p>
          </div>
        </div>
      ) : (
        <ul className="mt-3 divide-y divide-gray-100 rounded-xl border border-gray-200 bg-surface">
          {projects.map((project) => (
            <li key={project.id} className="flex flex-wrap items-center gap-3 px-4 py-3.5 tablet:px-5">
              <div className="min-w-0 flex-1">
                <p className="text-sm font-semibold text-gray-900">
                  {project.name} <code className="ml-1 rounded-md bg-gray-100 px-1.5 py-0.5 font-mono text-xs font-normal text-gray-700">{project.key}</code>
                </p>
                <p className="mt-0.5 text-[13px] text-gray-600">
                  Archived on {formatDate(project.archivedAt)}
                  {project.archivedBy ? ` by ${project.archivedBy}` : ""}
                </p>
              </div>
              <button
                type="button"
                disabled={update.isPending}
                onClick={() => restore(project)}
                aria-label={`Restore ${project.name}`}
                className={cn(ACTION, OUTLINE, "h-11 px-4 tablet:h-8 tablet:px-2.5 disabled:opacity-50")}
              >
                Restore
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

const CANCEL = "rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200";

function ArchiveDialog({ project, returnFocus, onClose }: { project: OrgProjectRow; returnFocus: HTMLElement | null; onClose: () => void }) {
  const update = useUpdateProject();
  const [error, setError] = useState<string | null>(null);
  const archive = () =>
    update.mutate(
      { id: project.id, change: { archived: true } },
      {
        onSuccess: () => {
          onClose();
          useToast.getState().add({ type: "success", title: "Project archived", message: project.name });
        },
        onError: (err) => setError(apiErrorMessage(err, `${project.name} was not archived.`)),
      },
    );
  return (
    <ResponsiveDialog
      alert
      title={`Archive ${project.name}?`}
      description="Its tasks, repositories and settings are kept. Nobody can open it, and its background work stops. Restore it any time from Projects → Archived."
      returnFocus={returnFocus}
      onClose={onClose}
    >
      {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
      <DialogActions>
        <button type="button" onClick={onClose} className={CANCEL}>
          Cancel
        </button>
        <button
          type="button"
          onClick={archive}
          disabled={update.isPending}
          className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
        >
          {update.isPending ? "Archiving…" : "Archive"}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}

function RenameDialog({ project, returnFocus, onClose }: { project: OrgProjectRow; returnFocus: HTMLElement | null; onClose: () => void }) {
  const update = useUpdateProject();
  const [name, setName] = useState(project.name);
  const [error, setError] = useState<string | null>(null);
  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    setError(null);
    update.mutate(
      { id: project.id, change: { name: name.trim() } },
      { onSuccess: onClose, onError: (err) => setError(apiErrorMessage(err, `${project.name} was not renamed.`)) },
    );
  };
  return (
    <ResponsiveDialog title={`Rename ${project.name}`} returnFocus={returnFocus} onClose={onClose}>
      <form onSubmit={submit} className="space-y-4">
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-gray-700">Name</span>
          <input type="text" required maxLength={200} autoFocus value={name} onChange={(e) => setName(e.target.value)} className="input h-11 tablet:h-10" />
          <span className="mt-1 block text-xs text-gray-600">
            Its key, <span className="font-mono">{project.key}</span>, and its address stay as they are.
          </span>
        </label>
        {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
        <DialogActions>
          <button type="button" onClick={onClose} className={CANCEL}>
            Cancel
          </button>
          <button
            type="submit"
            disabled={update.isPending || !name.trim() || name.trim() === project.name}
            className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
          >
            {update.isPending ? "Saving…" : "Save"}
          </button>
        </DialogActions>
      </form>
    </ResponsiveDialog>
  );
}
