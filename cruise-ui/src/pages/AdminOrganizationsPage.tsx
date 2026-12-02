import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import type { AdminOrganization, OrganizationStatus } from "@/features/admin/api";
import { useAdminOrganizations } from "@/features/admin/hooks";
import { LocalSessionsDialog, LocalSessionsSwitch, ResumeDialog, StatusBadge, SuspendDialog } from "@/features/admin/OrganizationDialogs";
import { formatDate, hostOf } from "@/features/admin/format";
import { initialOf } from "@/features/projects/projects";
import { PLATFORM_SECTION } from "@/features/settings/workspace/sections";
import { authApi } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { ADMIN_ROUTES } from "@/shared/routes";
import { TableSkeleton } from "@/shared/ui/Skeleton";
import { cn } from "@/shared/ui/utils";

const STATUS_TABS: { id: "ALL" | OrganizationStatus; label: string }[] = [
  { id: "ALL", label: "All" },
  { id: "ACTIVE", label: "Active" },
  { id: "SUSPENDED", label: "Suspended" },
  { id: "PENDING", label: "Pending" },
  { id: "ARCHIVED", label: "Archived" },
];

/**
 * Organizations (AdminOrgs): status, size and managers of every organization on Cruise — metadata only.
 * `AdminShell` already keeps anyone without the ADMIN role from reaching this page. The name links to AdminOrg
 * (`/admin/organizations/{id}`); "Open" is that same link, spelled out for the row's full width.
 */
export function AdminOrganizationsPage() {
  const { data, isLoading, error, refetch } = useAdminOrganizations();
  const [tab, setTab] = useState<"ALL" | OrganizationStatus>("ALL");
  const { data: options } = useQuery({ queryKey: ["auth-options"], queryFn: authApi.options, staleTime: 300_000 });

  const counts = useMemo(() => {
    const byStatus = new Map<OrganizationStatus, number>();
    for (const row of data ?? []) byStatus.set(row.status, (byStatus.get(row.status) ?? 0) + 1);
    return byStatus;
  }, [data]);
  const rows = data ?? [];
  const tabs = STATUS_TABS.filter((t) => t.id === "ALL" || t.id === "ACTIVE" || t.id === "SUSPENDED" || (counts.get(t.id) ?? 0) > 0);
  const shown = tab === "ALL" ? rows : rows.filter((row) => row.status === tab);

  const [suspending, setSuspending] = useState<AdminOrganization | null>(null);
  const [resuming, setResuming] = useState<AdminOrganization | null>(null);
  const [togglingLocal, setTogglingLocal] = useState<AdminOrganization | null>(null);

  return (
    // Laid out by the page's own width: cards below 48rem, the table from it, every column from 72rem.
    <div className="@container space-y-6">
      <div>
        <h2 className="text-[22px] font-bold leading-7 text-gray-900 tablet:text-2xl">Organizations</h2>
        <p className="mt-1 text-sm text-gray-600">Status, size and managers of every organization on Cruise.</p>
      </div>

      {options && (
        <p className="text-sm text-gray-600">
          Sign-up mode: <span className="font-medium text-gray-900">{options.signupMode}</span>{" "}
          <Link to={`${ADMIN_ROUTES.settings}?section=${PLATFORM_SECTION.signUp}`} className="font-medium text-blue-700 hover:text-blue-900">
            · Change
          </Link>
        </p>
      )}

      <div role="tablist" aria-label="Organizations by status" className="-mx-4 flex gap-1 overflow-x-auto border-b border-gray-200 px-4 tablet:mx-0 tablet:px-0">
        {tabs.map((t) => (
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
            {t.label} <span className="ml-1 text-xs text-gray-400">{t.id === "ALL" ? rows.length : (counts.get(t.id) ?? 0)}</span>
          </button>
        ))}
      </div>

      {isLoading ? (
        <TableSkeleton rows={4} cols={8} />
      ) : error ? (
        <p className="rounded-xl border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">
          {apiErrorMessage(error, "Could not load the organizations.")}{" "}
          <button type="button" onClick={() => void refetch()} className="font-medium text-blue-700 hover:text-blue-900">
            retry
          </button>
        </p>
      ) : shown.length === 0 ? (
        <p className="rounded-xl border border-dashed border-gray-300 bg-surface p-6 text-center text-sm text-gray-600">No organizations here.</p>
      ) : (
        <>
          {/* Cards, below 48rem. */}
          <ul className="flex flex-col gap-2.5 @[48rem]:hidden">
            {shown.map((row) => (
              <li key={row.id}>
                <OrganizationCard
                  row={row}
                  onSuspend={() => setSuspending(row)}
                  onResume={() => setResuming(row)}
                  onToggleLocal={() => setTogglingLocal(row)}
                />
              </li>
            ))}
          </ul>
          {/* The table, from 48rem: Managers, Created and Session limit get columns of their own from 72rem. */}
          <div className="hidden overflow-hidden rounded-xl border border-gray-200 bg-surface @[48rem]:block">
            <table className="w-full table-fixed border-collapse text-sm">
              <caption className="sr-only">Organizations on Cruise</caption>
              <thead>
                <tr className="bg-gray-50 text-left text-[13px] font-medium text-gray-600">
                  <th scope="col" className="py-3 pl-5 pr-3 font-medium">Organization</th>
                  <th scope="col" className="w-[7.5rem] p-3 font-medium">Status</th>
                  <th scope="col" className="w-[6.5rem] p-3 font-medium">Projects</th>
                  <th scope="col" className="w-[5.5rem] p-3 font-medium">Members</th>
                  <th scope="col" className="hidden w-[11rem] p-3 font-medium @[72rem]:table-cell">Managers</th>
                  <th scope="col" className="hidden w-[7rem] p-3 font-medium @[72rem]:table-cell">Created</th>
                  <th scope="col" className="w-[6.5rem] p-3 font-medium">Local sessions</th>
                  <th scope="col" className="hidden w-[6.5rem] p-3 font-medium @[72rem]:table-cell">Session limit</th>
                  <th scope="col" className="w-[12rem] py-3 pl-3 pr-5 text-right font-medium">
                    <span className="sr-only">Actions</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {shown.map((row) => (
                  <OrganizationRow
                    key={row.id}
                    row={row}
                    onSuspend={() => setSuspending(row)}
                    onResume={() => setResuming(row)}
                    onToggleLocal={() => setTogglingLocal(row)}
                  />
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}

      <p className="text-[13px] text-gray-500">Metadata only: tasks, logs and setting values stay inside each organization.</p>

      {suspending && <SuspendDialog organization={suspending} onClose={() => setSuspending(null)} />}
      {resuming && <ResumeDialog organization={resuming} onClose={() => setResuming(null)} />}
      {togglingLocal && <LocalSessionsDialog organization={togglingLocal} onClose={() => setTogglingLocal(null)} />}
    </div>
  );
}

function OrganizationRow({
  row,
  onSuspend,
  onResume,
  onToggleLocal,
}: {
  row: AdminOrganization;
  onSuspend: () => void;
  onResume: () => void;
  onToggleLocal: () => void;
}) {
  return (
    <tr className="border-t border-gray-100 align-top">
      <td className="py-3.5 pl-5 pr-3">
        <div className="flex items-start gap-3">
          <span aria-hidden="true" className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-gray-100 text-xs font-semibold text-gray-600">
            {initialOf(row.name)}
          </span>
          <div className="min-w-0">
            <Link to={ADMIN_ROUTES.organization(row.id)} className="break-words font-semibold text-gray-900 hover:text-blue-800 hover:underline">
              {row.name}
            </Link>
            <p className="truncate text-xs text-gray-500">
              {hostOf(row.website) ?? "No website"}
              {row.firstProject && ` · ${row.firstProject.name}`}
            </p>
            {/* What the columns from 72rem hold, in one line under the name until then. */}
            <p className="mt-0.5 text-xs text-gray-500 [overflow-wrap:anywhere] @[72rem]:hidden">
              {managersOf(row)} · {createdOf(row)} · {limitOf(row)}
            </p>
          </div>
        </div>
      </td>
      <td className="p-3">
        <StatusBadge row={row} />
      </td>
      <td className="p-3 text-gray-700">
        {row.projects.live} <span className="block text-xs text-gray-400">{row.projects.archived} archived</span>
      </td>
      <td className="p-3 text-gray-700">{row.members}</td>
      <td className="hidden p-3 text-gray-700 [overflow-wrap:anywhere] @[72rem]:table-cell">
        {row.managers.length === 0 ? "—" : row.managers.map((m) => m.name || m.email).join(", ")}
      </td>
      <td className="hidden whitespace-nowrap p-3 text-gray-600 @[72rem]:table-cell">{formatDate(row.createdAt)}</td>
      <td className="p-3">
        <LocalSessionsSwitch row={row} onToggle={onToggleLocal} />
      </td>
      <td className="hidden whitespace-nowrap p-3 text-gray-700 @[72rem]:table-cell">
        {row.sessionLimit === null ? <span className="text-gray-500">The server's</span> : row.sessionLimit}
      </td>
      <td className="py-2.5 pl-3 pr-5 text-right">
        <div className="inline-flex flex-wrap items-center justify-end gap-2">
          <Link
            to={ADMIN_ROUTES.organization(row.id)}
            className="inline-flex h-8 items-center rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50"
          >
            Open
          </Link>
          {row.status === "SUSPENDED" ? (
            <button
              type="button"
              onClick={onResume}
              className="inline-flex h-8 items-center rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50"
            >
              Resume
            </button>
          ) : (
            <button
              type="button"
              onClick={onSuspend}
              className="inline-flex h-8 items-center rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50"
            >
              Suspend
            </button>
          )}
        </div>
      </td>
    </tr>
  );
}

function managersOf(row: AdminOrganization): string {
  return row.managers.length === 0 ? "No manager" : `Managers: ${row.managers.map((m) => m.name || m.email).join(", ")}`;
}

function createdOf(row: AdminOrganization): string {
  return `Created ${formatDate(row.createdAt)}`;
}

function limitOf(row: AdminOrganization): string {
  return row.sessionLimit === null ? "the server's session limit" : `session limit ${row.sessionLimit}`;
}

/** An organization on a phone or an upright tablet: what the table's row says, a line apiece, and its buttons at the foot. */
function OrganizationCard({
  row,
  onSuspend,
  onResume,
  onToggleLocal,
}: {
  row: AdminOrganization;
  onSuspend: () => void;
  onResume: () => void;
  onToggleLocal: () => void;
}) {
  const button = "inline-flex h-11 flex-1 items-center justify-center rounded-lg border border-gray-300 bg-surface px-3 text-sm font-medium text-gray-700 hover:bg-gray-50";
  return (
    <article className="flex flex-col gap-3 rounded-xl border border-gray-200 bg-surface p-4">
      <div className="flex items-start gap-3">
        <span aria-hidden="true" className="grid h-9 w-9 shrink-0 place-items-center rounded-full bg-gray-100 text-xs font-semibold text-gray-600">
          {initialOf(row.name)}
        </span>
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
            <Link to={ADMIN_ROUTES.organization(row.id)} className="break-words text-[15px] font-semibold text-gray-900 hover:underline">
              {row.name}
            </Link>
            <StatusBadge row={row} />
          </div>
          <p className="truncate text-xs text-gray-500">
            {hostOf(row.website) ?? "No website"}
            {row.firstProject && ` · ${row.firstProject.name}`}
          </p>
        </div>
      </div>
      <dl className="grid grid-cols-2 gap-x-4 gap-y-2 text-[13px]">
        <div>
          <dt className="text-xs text-gray-500">Projects</dt>
          <dd className="text-gray-900">
            {row.projects.live} <span className="text-gray-500">({row.projects.archived} archived)</span>
          </dd>
        </div>
        <div>
          <dt className="text-xs text-gray-500">Members</dt>
          <dd className="text-gray-900">{row.members}</dd>
        </div>
        <div className="col-span-2">
          <dt className="text-xs text-gray-500">Managers</dt>
          <dd className="text-gray-900 [overflow-wrap:anywhere]">{row.managers.length === 0 ? "—" : row.managers.map((m) => m.name || m.email).join(", ")}</dd>
        </div>
        <div>
          <dt className="text-xs text-gray-500">Created</dt>
          <dd className="text-gray-900">{formatDate(row.createdAt)}</dd>
        </div>
        <div>
          <dt className="text-xs text-gray-500">Session limit</dt>
          <dd className="text-gray-900">{row.sessionLimit === null ? "The server's" : row.sessionLimit}</dd>
        </div>
      </dl>
      <div className="flex min-h-11 items-center justify-between gap-3 border-t border-gray-100 pt-3 text-sm text-gray-700">
        Local sessions
        <LocalSessionsSwitch row={row} onToggle={onToggleLocal} />
      </div>
      <div className="flex gap-2">
        <Link to={ADMIN_ROUTES.organization(row.id)} className={button}>
          Open
        </Link>
        <button type="button" onClick={row.status === "SUSPENDED" ? onResume : onSuspend} className={button}>
          {row.status === "SUSPENDED" ? "Resume" : "Suspend"}
        </button>
      </div>
    </article>
  );
}
