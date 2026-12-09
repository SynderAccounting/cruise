import { useState } from "react";
import { Link, useParams } from "react-router-dom";
import type { AdminOrgProject } from "@/features/admin/api";
import { useAdminAudit, useAdminOrganization } from "@/features/admin/hooks";
import { DeleteProjectDialog } from "@/features/admin/DeleteProjectDialog";
import { formatDate, hostOf } from "@/features/admin/format";
import { OrganizationActions } from "@/features/admin/OrganizationActions";
import { StatusBadge } from "@/features/admin/OrganizationDialogs";
import { OrganizationOverviewTab } from "@/features/admin/OrganizationOverviewTab";
import { OrganizationProjectsTab } from "@/features/admin/OrganizationProjectsTab";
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

/**
 * AdminOrg (`/admin/organizations/{id}`): one organization's metadata — never its setting values, tasks or
 * logs. Its actions ([OrganizationActions], Delete organization among them for a closed or suspended one), Overview,
 * Projects (with Delete on an archived one) and Admin actions (the platform audit filtered to it).
 */
export function AdminOrganizationPage() {
  const { id = "" } = useParams<{ id: string }>();
  const { data: organization, error, refetch } = useAdminOrganization(id);
  const [tab, setTab] = useState<Tab>("overview");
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
        <OrganizationActions organization={organization} />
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

      {tab === "overview" && <OrganizationOverviewTab organization={organization} />}
      {tab === "projects" && <OrganizationProjectsTab projects={organization.projects} onDelete={setDeleting} />}
      {tab === "actions" && <AdminActionsTab orgId={organization.id} />}

      <p className="text-[13px] text-gray-500">
        Metadata only. {organization.name}'s setting values, tasks and logs are not shown to Cruise admins.
      </p>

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
