import { useState } from "react";
import { Link } from "react-router-dom";
import { ChevronDown, ChevronRight, AlertTriangle } from "lucide-react";
import { ADMIN_ROUTES } from "@/shared/routes";
import { Pagination } from "@/shared/ui/Pagination";
import { cn } from "@/shared/ui/utils";
import { formatAction, formatModule } from "./labels";

/** One row of `/api/audit` or `/api/admin/audit`: [targetEntity]/[targetId]/[targetName] name what an admin
 *  action touched — an organization, so far — null for everything else. */
export interface AuditLogEntry {
  id: string;
  username: string;
  action: string;
  module: string | null;
  outcome: string;
  summary: string | null;
  warnings: string[];
  context: Record<string, string> | null;
  timestamp: string;
  targetEntity?: string | null;
  targetId?: string | null;
  targetName?: string | null;
}

/**
 * An audit log's table and pagination, shared by the platform's audit (`AdminAuditPage`) and an organization's
 * Admin actions (`AdminOrganizationPage`) — only the first shows [showOrganization]'s column, linking to the
 * organization's AdminOrg page. Laid out by its own width: a card per row below 48rem, the table from it, User a column
 * of its own from 64rem.
 */
export function AuditTable({
  items,
  page,
  pageSize,
  totalItems,
  onPageChange,
  onPageSizeChange,
  showOrganization = false,
}: {
  items: AuditLogEntry[];
  page: number;
  pageSize: number;
  totalItems: number;
  onPageChange: (page: number) => void;
  onPageSizeChange: (size: number) => void;
  showOrganization?: boolean;
}) {
  const [expandedId, setExpandedId] = useState<string | null>(null);

  if (items.length === 0) {
    return <p className="text-gray-500 py-8 text-center">No audit entries found.</p>;
  }

  return (
    <div className="@container">
      <ul className="flex flex-col gap-2 @[48rem]:hidden">
        {items.map((entry) => (
          <AuditCard
            key={entry.id}
            entry={entry}
            showOrganization={showOrganization}
            expanded={expandedId === entry.id}
            onToggle={() => setExpandedId(expandedId === entry.id ? null : entry.id)}
          />
        ))}
      </ul>
      <div className="relative hidden rounded-lg border border-gray-200 bg-surface @[48rem]:block">
        <table className="w-full table-fixed text-sm">
          <thead>
            <tr className="border-b border-gray-200 bg-gray-50">
              <th className="w-8 px-2 py-3" />
              <th className="w-[10.5rem] px-4 py-3 text-left font-medium text-gray-600">Timestamp</th>
              <th className="hidden w-[21%] px-4 py-3 text-left font-medium text-gray-600 @[64rem]:table-cell">User</th>
              <th className="w-[20%] px-4 py-3 text-left font-medium text-gray-600">Action</th>
              {showOrganization && <th className="w-[14%] px-4 py-3 text-left font-medium text-gray-600">Organization</th>}
              <th className="px-4 py-3 text-left font-medium text-gray-600">Summary</th>
              <th className="w-[6.5rem] px-4 py-3 text-left font-medium text-gray-600">Outcome</th>
            </tr>
          </thead>
          <tbody>
            {items.map((entry) => (
              <AuditRow
                key={entry.id}
                entry={entry}
                showOrganization={showOrganization}
                expanded={expandedId === entry.id}
                onToggle={() => setExpandedId(expandedId === entry.id ? null : entry.id)}
              />
            ))}
          </tbody>
        </table>
      </div>

      <Pagination page={page} pageSize={pageSize} totalItems={totalItems} onPageChange={onPageChange} onPageSizeChange={onPageSizeChange} />
    </div>
  );
}

function hasDetailsOf(entry: AuditLogEntry): boolean {
  return entry.warnings.length > 0 || (!!entry.context && Object.keys(entry.context).length > 0);
}

/** The organization an admin action touched: a link to its page, or its name where it has none. */
function OrganizationOf({ entry }: { entry: AuditLogEntry }) {
  return entry.targetEntity === "organization" && entry.targetId && entry.targetName ? (
    <Link to={ADMIN_ROUTES.organization(entry.targetId)} className="font-medium text-blue-700 hover:text-blue-900">
      {entry.targetName}
    </Link>
  ) : (
    <>{entry.targetName ?? "—"}</>
  );
}

function OutcomeChip({ outcome }: { outcome: string }) {
  return (
    <span
      className={cn(
        "whitespace-nowrap rounded-full px-2 py-0.5 text-xs font-medium",
        outcome === "SUCCESS" ? "bg-green-100 text-green-700" : "bg-red-100 text-red-700",
      )}
    >
      {outcome}
    </span>
  );
}

/** A row on a phone or an upright tablet: the action and its outcome, who and when, the organization, the summary — and its details behind a button. */
function AuditCard({
  entry,
  showOrganization,
  expanded,
  onToggle,
}: {
  entry: AuditLogEntry;
  showOrganization: boolean;
  expanded: boolean;
  onToggle: () => void;
}) {
  return (
    <li className="flex flex-col gap-1.5 rounded-xl border border-gray-200 bg-surface px-4 py-3">
      <div className="flex items-start justify-between gap-3">
        <p className="min-w-0 text-sm">
          <span className="font-semibold text-gray-900">{formatAction(entry.action)}</span>
          <span className="ml-1.5 text-xs text-gray-400">{formatModule(entry.module)}</span>
        </p>
        <OutcomeChip outcome={entry.outcome} />
      </div>
      <p className="text-xs text-gray-500 [overflow-wrap:anywhere]">
        {entry.username} · {new Date(entry.timestamp).toLocaleString()}
      </p>
      {showOrganization && entry.targetName && (
        <p className="text-[13px] text-gray-700">
          <OrganizationOf entry={entry} />
        </p>
      )}
      {entry.summary && <p className={cn("text-[13px] [overflow-wrap:anywhere]", entry.outcome === "SUCCESS" ? "text-gray-700" : "text-red-700")}>{entry.summary}</p>}
      {hasDetailsOf(entry) && (
        <>
          <button
            type="button"
            aria-expanded={expanded}
            onClick={onToggle}
            className="-mx-1 inline-flex min-h-11 items-center gap-1 self-start rounded-lg px-1 text-[13px] font-medium text-blue-700"
          >
            {expanded ? <ChevronDown className="h-4 w-4" aria-hidden="true" /> : <ChevronRight className="h-4 w-4" aria-hidden="true" />}
            Details
            {entry.warnings.length > 0 && <span className="text-yellow-700"> · {entry.warnings.length} warning{entry.warnings.length === 1 ? "" : "s"}</span>}
          </button>
          {expanded && <Details entry={entry} />}
        </>
      )}
    </li>
  );
}

/** A row's warnings and context, opened under it. */
function Details({ entry }: { entry: AuditLogEntry }) {
  return (
    <>
      {entry.warnings.length > 0 && (
        <div className="mb-2">
          <p className="text-xs font-medium text-yellow-700 mb-1">Warnings:</p>
          <ul className="space-y-0.5">
            {entry.warnings.map((w, i) => (
              <li key={i} className="text-xs text-yellow-700 flex items-start gap-1.5">
                <AlertTriangle className="w-3 h-3 mt-0.5 shrink-0" />
                {w}
              </li>
            ))}
          </ul>
        </div>
      )}
      {entry.context && Object.keys(entry.context).length > 0 && (
        <div>
          <p className="text-xs font-medium text-gray-500 mb-1">Context:</p>
          <div className="flex flex-wrap gap-x-4 gap-y-1">
            {Object.entries(entry.context).map(([key, value]) => (
              <span key={key} className="text-xs [overflow-wrap:anywhere]">
                <span className="text-gray-400">{key}:</span> <span className="text-gray-700 font-mono">{value}</span>
              </span>
            ))}
          </div>
        </div>
      )}
    </>
  );
}

function AuditRow({
  entry,
  showOrganization,
  expanded,
  onToggle,
}: {
  entry: AuditLogEntry;
  showOrganization: boolean;
  expanded: boolean;
  onToggle: () => void;
}) {
  const hasDetails = hasDetailsOf(entry);
  const Chevron = expanded ? ChevronDown : ChevronRight;
  const colSpan = showOrganization ? 6 : 5;

  return (
    <>
      <tr
        className={cn("border-b border-gray-100 hover:bg-gray-50 transition-colors", hasDetails && "cursor-pointer")}
        onClick={hasDetails ? onToggle : undefined}
      >
        <td className="px-2 py-3 text-gray-400">{hasDetails && <Chevron className="w-4 h-4" />}</td>
        <td className="px-4 py-3 text-xs text-gray-500 whitespace-nowrap">{new Date(entry.timestamp).toLocaleString()}</td>
        <td className="hidden px-4 py-3 text-gray-700 @[64rem]:table-cell">
          <span className="block truncate" title={entry.username}>
            {entry.username}
          </span>
        </td>
        <td className="px-4 py-3">
          <span className="text-gray-800">{formatAction(entry.action)}</span>
          <span className="ml-1.5 text-gray-400 text-xs">{formatModule(entry.module)}</span>
          {/* Who, under the action until User has a column of its own. */}
          <span className="block text-xs text-gray-500 [overflow-wrap:anywhere] @[64rem]:hidden">{entry.username}</span>
        </td>
        {showOrganization && (
          <td className="px-4 py-3 text-sm text-gray-700 [overflow-wrap:anywhere]">
            <OrganizationOf entry={entry} />
          </td>
        )}
        <td className="px-4 py-3">
          <div className="flex items-center gap-2">
            <span className={cn("min-w-0 text-sm [overflow-wrap:anywhere]", entry.outcome === "SUCCESS" ? "text-gray-700" : "text-red-700")}>{entry.summary ?? "—"}</span>
            {entry.warnings.length > 0 && (
              <span className="inline-flex items-center gap-0.5 px-1.5 py-0.5 bg-yellow-100 text-yellow-700 rounded text-xs font-medium">
                <AlertTriangle className="w-3 h-3" />
                {entry.warnings.length}
              </span>
            )}
          </div>
        </td>
        <td className="px-4 py-3">
          <OutcomeChip outcome={entry.outcome} />
        </td>
      </tr>

      {expanded && hasDetails && (
        <tr className="bg-gray-50/50">
          <td />
          <td colSpan={colSpan} className="px-4 py-3">
            <Details entry={entry} />
          </td>
        </tr>
      )}
    </>
  );
}
