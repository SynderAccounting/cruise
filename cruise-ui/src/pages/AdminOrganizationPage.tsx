import { useState } from "react";
import { Link, useParams } from "react-router-dom";
import type { AdminOrganizationDetail, AdminOrgProject, ConnectionPresence } from "@/features/admin/api";
import { useAdminAudit, useAdminOrganization } from "@/features/admin/hooks";
import { DeleteProjectDialog } from "@/features/admin/DeleteProjectDialog";
import { formatDate, hostOf } from "@/features/admin/format";
import { LocalSessionsDialog, ResumeDialog, StatusBadge, SuspendDialog } from "@/features/admin/OrganizationDialogs";
import { OrganizationIntegrations } from "@/features/admin/OrganizationIntegrations";
import { EngineSubscriptions } from "@/features/admin/EngineSubscriptions";
import { OutboundExemption } from "@/features/admin/OutboundExemption";
import { QaSwitch } from "@/features/admin/QaSwitch";
import { SessionLimit } from "@/features/admin/SessionLimit";
import { AuditTable } from "@/features/audit/AuditTable";
import { initialOf } from "@/features/projects/projects";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { ADMIN_ROUTES } from "@/shared/routes";
import { PageSkeleton } from "@/shared/ui/Skeleton";
import { cn } from "@/shared/ui/utils";

type Tab = "overview" | "projects" | "actions";

const TABS: { id: Tab; label: string }[] = [
  { id: "overview", label: "Overview" },
  { id: "projects", label: "Projects" },
  { id: "actions", label: "Admin actions" },
];

function connectionLabel(c: ConnectionPresence): string {
  if (c.organization) return "Set";
  if (c.projects > 0) return `Set in ${c.projects} project${c.projects === 1 ? "" : "s"}`;
  return "Not set";
}

/**
 * AdminOrg (`/admin/organizations/{id}`): one organization's metadata — never its setting values, tasks or
 * logs. Overview, Projects (with Delete on an archived one, §2.4) and Admin actions (the platform audit filtered to it).
 */
export function AdminOrganizationPage() {
  const { id = "" } = useParams<{ id: string }>();
  const { data: organization, error, refetch } = useAdminOrganization(id);
  const [tab, setTab] = useState<Tab>("overview");
  const [suspending, setSuspending] = useState(false);
  const [resuming, setResuming] = useState(false);
  const [togglingLocal, setTogglingLocal] = useState(false);
  const [deleting, setDeleting] = useState<AdminOrgProject | null>(null);

  if (!organization) {
    return error ? (
      <p className="rounded-xl border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">
        {apiErrorMessage(error, "Could not load this organization.")}{" "}
        <button type="button" onClick={() => void refetch()} className="font-medium text-blue-700 hover:text-blue-900">
          retry
        </button>
      </p>
    ) : (
      <PageSkeleton />
    );
  }

  return (
    // Laid out by the page's own width: the overview's cards side by side from 48rem, the projects as a table from 40rem.
    <div className="@container space-y-6">
      <nav aria-label="Breadcrumb" className="text-sm text-gray-500">
        <Link to={ADMIN_ROUTES.organizations} className="hover:text-gray-700 hover:underline">
          Organizations
        </Link>
        <span className="mx-1.5">/</span>
        <span className="text-gray-700">{organization.name}</span>
      </nav>

      <div className="flex flex-wrap items-start justify-between gap-4 rounded-xl border border-gray-200 bg-surface p-4 tablet:p-5">
        <div className="flex min-w-0 flex-[1_1_20rem] items-start gap-4">
          <span aria-hidden="true" className="grid h-12 w-12 shrink-0 place-items-center rounded-full bg-gray-100 text-base font-semibold text-gray-600">
            {initialOf(organization.name)}
          </span>
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-xl font-bold text-gray-900 [overflow-wrap:anywhere]">{organization.name}</h2>
              <StatusBadge row={organization} />
            </div>
            <p className="mt-1 text-sm text-gray-600 [overflow-wrap:anywhere]">{hostOf(organization.website) ?? "No website"}</p>
            <p className="mt-0.5 text-xs text-gray-500 [overflow-wrap:anywhere]">
              Created {formatDate(organization.createdAt)}
              {organization.createdBy && ` by ${organization.createdBy}`}
            </p>
          </div>
        </div>
        <div className="flex w-full flex-wrap items-center gap-2 tablet:w-auto [&>button]:h-11 [&>button]:flex-1 tablet:[&>button]:h-9 tablet:[&>button]:flex-none">
          {organization.status === "SUSPENDED" ? (
            <button
              type="button"
              onClick={() => setResuming(true)}
              className="inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
            >
              Resume
            </button>
          ) : (
            <button
              type="button"
              onClick={() => setSuspending(true)}
              className="inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
            >
              Suspend
            </button>
          )}
          <button
            type="button"
            onClick={() => setTogglingLocal(true)}
            className="inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
          >
            {organization.localSessions ? "Turn off local sessions" : "Turn on local sessions"}
          </button>
        </div>
      </div>

      <div role="tablist" aria-label="Organization" className="-mx-4 flex gap-1 overflow-x-auto border-b border-gray-200 px-4 tablet:mx-0 tablet:px-0">
        {TABS.map((t) => (
          <button
            key={t.id}
            type="button"
            role="tab"
            aria-selected={tab === t.id}
            onClick={() => setTab(t.id)}
            className={cn(
              "-mb-px min-h-11 shrink-0 whitespace-nowrap border-b-2 px-4 py-2 text-sm font-medium tablet:min-h-0",
              tab === t.id ? "border-blue-600 text-blue-700" : "border-transparent text-gray-500 hover:text-gray-700",
            )}
          >
            {t.label}
          </button>
        ))}
      </div>

      {tab === "overview" && <OverviewTab organization={organization} />}
      {tab === "projects" && <ProjectsTab projects={organization.projects} onDelete={setDeleting} />}
      {tab === "actions" && <AdminActionsTab orgId={organization.id} />}

      <p className="text-[13px] text-gray-500">
        Metadata only. {organization.name}'s setting values, tasks and logs are not shown to Cruise admins.
      </p>

      {suspending && <SuspendDialog organization={organization} onClose={() => setSuspending(false)} />}
      {resuming && <ResumeDialog organization={organization} onClose={() => setResuming(false)} />}
      {togglingLocal && <LocalSessionsDialog organization={organization} onClose={() => setTogglingLocal(false)} />}
      {deleting && (
        <DeleteProjectDialog
          orgId={organization.id}
          projectId={deleting.id}
          projectName={deleting.name}
          onClose={() => setDeleting(null)}
          onDeleted={() => setDeleting(null)}
        />
      )}
    </div>
  );
}

function Field({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="flex flex-col gap-0.5 py-2">
      <dt className="text-xs font-medium uppercase tracking-wide text-gray-500">{label}</dt>
      <dd className="text-sm text-gray-900 [overflow-wrap:anywhere]">{children}</dd>
    </div>
  );
}

function Card({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <section className="min-w-0 rounded-xl border border-gray-200 bg-surface p-4 tablet:p-5">
      <h3 className="text-base font-semibold text-gray-900">{title}</h3>
      <dl className="mt-2 divide-y divide-gray-100">{children}</dl>
    </section>
  );
}

function OverviewTab({ organization }: { organization: AdminOrganizationDetail }) {
  return (
    <div className="grid gap-4 @[48rem]:grid-cols-2">
      <Card title="Organization">
        <Field label="Status">
          {organization.status === "SUSPENDED" && organization.statusChangedAt
            ? `Suspended ${formatDate(organization.statusChangedAt)}${organization.statusChangedBy ? ` by ${organization.statusChangedBy}` : ""}${organization.statusReason ? `: ${organization.statusReason}` : ""}`
            : organization.status.charAt(0) + organization.status.slice(1).toLowerCase()}
        </Field>
        <Field label="Website">{organization.website ?? "—"}</Field>
        <Field label="Created">
          {formatDate(organization.createdAt)}
          {organization.createdBy && ` by ${organization.createdBy}`}
        </Field>
      </Card>

      <Card title="People">
        <Field label="Members">
          {organization.people.members} ·{" "}
          <Link to={`${ADMIN_ROUTES.people}?org=${organization.id}`} className="font-medium text-blue-700 hover:text-blue-900">
            See in People
          </Link>
        </Field>
        <Field label="Managers">
          {organization.people.managers.length === 0
            ? "—"
            : organization.people.managers.map((m) => (m.name ? `${m.name} (${m.email})` : m.email)).join(", ")}
        </Field>
        <Field label="Disabled accounts">{organization.people.disabled}</Field>
        <Field label="Pending invitations">{organization.people.invitationsPending}</Field>
      </Card>

      <Card title="Connections — set or not, never values">
        <Field label="Jira">{connectionLabel(organization.connections.jira)}</Field>
        <Field label="GitHub">{connectionLabel(organization.connections.github)}</Field>
        <Field label="Slack">{connectionLabel(organization.connections.slack)}</Field>
        <Field label="Claude">{connectionLabel(organization.connections.claude)}</Field>
      </Card>

      <Card title="Sessions">
        <Field label="Local sessions">{organization.localSessions ? "On" : "Off"}</Field>
        <Field label="Concurrent sessions">
          <SessionLimit key={organization.sessionLimit ?? "server"} organization={organization} />
        </Field>
        <Field label="Agents">
          {organization.agents.active} active, {organization.agents.disabled} disabled
        </Field>
      </Card>

      <QaSwitch orgId={organization.id} organization={organization.name} enabled={organization.qaEnabled} />

      <OutboundExemption orgId={organization.id} organization={organization.name} exempt={organization.outboundExempt} />

      <EngineSubscriptions orgId={organization.id} organization={organization.name} allowed={organization.engineSubscriptions} />

      {organization.integrations && (
        <OrganizationIntegrations orgId={organization.id} organization={organization.name} integrations={organization.integrations} />
      )}
    </div>
  );
}

function ProjectsTab({ projects, onDelete }: { projects: AdminOrgProject[]; onDelete: (project: AdminOrgProject) => void }) {
  const sorted = [...projects].sort((a, b) => Number(!!a.archivedAt) - Number(!!b.archivedAt));
  if (sorted.length === 0) {
    return <p className="rounded-xl border border-dashed border-gray-300 bg-surface p-6 text-center text-sm text-gray-600">No projects here.</p>;
  }
  return (
    <>
      {/* Cards, below 40rem. */}
      <ul className="flex flex-col gap-2.5 @[40rem]:hidden">
        {sorted.map((project) => (
          <li key={project.id} className="flex flex-col gap-2 rounded-xl border border-gray-200 bg-surface p-4">
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0">
                <p className="font-semibold text-gray-900 [overflow-wrap:anywhere]">{project.name}</p>
                <p className="text-xs text-gray-500">{project.key}</p>
              </div>
              <ProjectStatus project={project} />
            </div>
            <p className="text-xs text-gray-500 [overflow-wrap:anywhere]">
              Created {formatDate(project.createdAt)}
              {project.createdBy && ` by ${project.createdBy}`}
              {project.archivedAt && ` · archived ${formatDate(project.archivedAt)}${project.archivedBy ? ` by ${project.archivedBy}` : ""}`}
            </p>
            {project.archivedAt && (
              <DeleteProjectButton project={project} onDelete={onDelete} className="h-11 w-full justify-center" />
            )}
          </li>
        ))}
      </ul>
      <div className="hidden rounded-xl border border-gray-200 bg-surface @[40rem]:block">
        <table className="w-full table-fixed border-collapse text-sm">
          <thead>
            <tr className="bg-gray-50 text-left text-[13px] font-medium text-gray-600">
              <th scope="col" className="py-3 pl-5 pr-3 font-medium">Project</th>
              <th scope="col" className="w-[6.5rem] p-3 font-medium">Status</th>
              <th scope="col" className="w-[24%] p-3 font-medium">Created</th>
              <th scope="col" className="w-[24%] p-3 font-medium">Archived</th>
              <th scope="col" className="w-[7rem] py-3 pl-3 pr-5 text-right font-medium">
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {sorted.map((project) => (
              <tr key={project.id} className="border-t border-gray-100 align-top">
                <td className="py-3 pl-5 pr-3">
                  <p className="font-semibold text-gray-900 [overflow-wrap:anywhere]">{project.name}</p>
                  <p className="text-xs text-gray-500">{project.key}</p>
                </td>
                <td className="p-3">
                  <ProjectStatus project={project} />
                </td>
                <td className="p-3 text-gray-600">
                  {formatDate(project.createdAt)}
                  {project.createdBy && <span className="block text-xs text-gray-400 [overflow-wrap:anywhere]">{project.createdBy}</span>}
                </td>
                <td className="p-3 text-gray-600">
                  {project.archivedAt ? (
                    <>
                      {formatDate(project.archivedAt)}
                      {project.archivedBy && <span className="block text-xs text-gray-400 [overflow-wrap:anywhere]">{project.archivedBy}</span>}
                    </>
                  ) : (
                    "—"
                  )}
                </td>
                <td className="whitespace-nowrap py-2.5 pl-3 pr-5 text-right">
                  {project.archivedAt && <DeleteProjectButton project={project} onDelete={onDelete} className="h-8" />}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}

function ProjectStatus({ project }: { project: AdminOrgProject }) {
  return (
    <span
      className={cn(
        "inline-flex shrink-0 rounded-full px-2 py-0.5 text-xs font-semibold",
        project.archivedAt ? "bg-gray-100 text-gray-600" : "bg-emerald-50 text-emerald-700",
      )}
    >
      {project.archivedAt ? "Archived" : "Live"}
    </span>
  );
}

/** Delete… on an archived project; greyed, with why on hover, where the project cannot be deleted. */
function DeleteProjectButton({ project, onDelete, className }: { project: AdminOrgProject; onDelete: (project: AdminOrgProject) => void; className?: string }) {
  return (
    <button
      type="button"
      onClick={() => onDelete(project)}
      disabled={!project.deletable}
      title={project.deletable ? undefined : "This project can't be deleted."}
      className={cn(
        "inline-flex items-center rounded-lg border border-red-300 bg-surface px-2.5 text-[13px] font-medium text-red-700 hover:bg-red-50 disabled:cursor-not-allowed disabled:opacity-50",
        className,
      )}
    >
      Delete…
    </button>
  );
}

function AdminActionsTab({ orgId }: { orgId: string }) {
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(25);
  const { data, isLoading } = useAdminAudit({ organization: orgId, page, size: pageSize });

  if (isLoading) return <p className="text-gray-500">Loading...</p>;
  if (!data || data.items.length === 0) {
    return <p className="rounded-xl border border-dashed border-gray-300 bg-surface p-6 text-center text-sm text-gray-600">No admin actions yet.</p>;
  }
  return (
    <AuditTable items={data.items} page={page} pageSize={pageSize} totalItems={data.totalElements} onPageChange={setPage} onPageSizeChange={setPageSize} />
  );
}
