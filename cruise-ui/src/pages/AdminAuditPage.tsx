import { useState } from "react";
import { AuditTable } from "@/features/audit/AuditTable";
import { useAdminAudit, useAdminOrganizations } from "@/features/admin/hooks";
import type { AdminAuditFilters } from "@/features/admin/api";
import { apiErrorMessage } from "@/shared/api/errorMessage";

const MODULES = ["platform", "settings", "delivery", "members", "users"];

/**
 * Platform audit (`/admin/audit`): the rows that belong to no organization — organization status, local
 * sessions, project delete, people actions, platform settings writes and reveals, test emails — and nothing an
 * organization's own members did inside it. The table is `AuditTable`, shared with the organization's own `/audit`.
 */
export function AdminAuditPage() {
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(25);
  const [username, setUsername] = useState("");
  const [module, setModule] = useState("");
  const [action, setAction] = useState("");
  const [outcome, setOutcome] = useState<"" | "SUCCESS" | "FAILURE">("");
  const [organization, setOrganization] = useState("");
  const { data: organizations } = useAdminOrganizations();

  const filters: AdminAuditFilters = {
    page,
    size: pageSize,
    username: username || undefined,
    module: module || undefined,
    action: action || undefined,
    outcome: outcome || undefined,
    organization: organization || undefined,
  };
  const { data, isLoading, error, refetch } = useAdminAudit(filters);
  const filtersActive = !!(username || module || action || outcome || organization);

  const reset =
    <T,>(set: (value: T) => void) =>
    (value: T) => {
      set(value);
      setPage(0);
    };

  return (
    <div className="space-y-6">
      <div>
        <h2 className="text-[22px] font-bold leading-7 text-gray-900 tablet:text-2xl">Platform audit</h2>
        <p className="mt-1 text-sm text-gray-600">What happens outside the organizations — never an organization's own log.</p>
      </div>

      {/* Two to a row on a phone, the user's filter across both; a row that wraps from a tablet up. */}
      <div className="grid grid-cols-2 gap-2.5 tablet:flex tablet:flex-wrap tablet:gap-3 [&>*]:h-11 [&>*]:min-w-0 tablet:[&>*]:h-auto [&>*]:tablet:max-w-xs">
        <input
          type="text"
          aria-label="Filter by user"
          placeholder="Filter by user..."
          value={username}
          onChange={(e) => reset(setUsername)(e.target.value)}
          className="input col-span-2"
        />
        <select aria-label="Module" value={module} onChange={(e) => reset(setModule)(e.target.value)} className="input">
          <option value="">All modules</option>
          {MODULES.map((m) => (
            <option key={m} value={m}>
              {m.charAt(0).toUpperCase() + m.slice(1)}
            </option>
          ))}
        </select>
        <input
          type="text"
          aria-label="Filter by action"
          placeholder="Filter by action..."
          value={action}
          onChange={(e) => reset(setAction)(e.target.value)}
          className="input"
        />
        <select aria-label="Outcome" value={outcome} onChange={(e) => reset(setOutcome)(e.target.value as "" | "SUCCESS" | "FAILURE")} className="input">
          <option value="">All outcomes</option>
          <option value="SUCCESS">Success</option>
          <option value="FAILURE">Failure</option>
        </select>
        <select aria-label="Organization" value={organization} onChange={(e) => reset(setOrganization)(e.target.value)} className="input">
          <option value="">All organizations</option>
          {(organizations ?? []).map((org) => (
            <option key={org.id} value={org.id}>
              {org.name}
            </option>
          ))}
        </select>
      </div>

      {error ? (
        <p className="rounded-xl border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">
          {apiErrorMessage(error, "Could not load the platform audit.")}{" "}
          <button type="button" onClick={() => void refetch()} className="font-medium text-blue-700 hover:text-blue-900">
            retry
          </button>
        </p>
      ) : isLoading ? (
        <p className="text-gray-500">Loading...</p>
      ) : !data || data.items.length === 0 ? (
        <p className="text-gray-500 py-8 text-center">
          {filtersActive ? "Nothing matches these filters." : "Nothing has happened outside the organizations yet."}
        </p>
      ) : (
        <AuditTable
          items={data.items}
          page={page}
          pageSize={pageSize}
          totalItems={data.totalElements}
          onPageChange={setPage}
          onPageSizeChange={setPageSize}
          showOrganization
        />
      )}
    </div>
  );
}
