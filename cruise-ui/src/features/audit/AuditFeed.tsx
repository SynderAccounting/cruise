import { useState } from "react";
import { Link } from "react-router-dom";
import { AlertTriangle, ChevronDown } from "lucide-react";
import { personColor, personInitials } from "@/shared/people";
import { anyProjectTaskPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import type { AuditLogEntry } from "./AuditTable";
import { actionLabel, cleanSummary, dayLabel, describe, timeRange, type FeedDay, type FeedGroup } from "./feed";

/**
 * The audit log as a feed: a heading per day with one quiet line of what it holds, and a line per person and thing, the
 * repeats folded (see `buildFeed`). A line opens to its rows, or to one row's context and warnings. Outcomes show only when
 * something failed. [partialLast]: more rows wait below, so the last day's numbers may be short.
 */
export function AuditFeed({ days, partialLast, nameOf }: { days: FeedDay[]; partialLast: boolean; nameOf: (email: string) => string }) {
  return (
    <div className="flex flex-col gap-5">
      {days.map((day, index) => (
        <section key={day.key} aria-labelledby={`audit-day-${day.key}`} className="flex flex-col gap-2">
          <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-0.5">
            <h2 id={`audit-day-${day.key}`} className="text-sm font-semibold text-gray-800">
              {dayLabel(day.date)}
            </h2>
            <p className="text-xs text-gray-500">
              {daySummary(day, partialLast && index === days.length - 1)}
              {day.failed > 0 && <span className="font-semibold text-red-700"> · {day.failed} failed</span>}
            </p>
          </div>
          <ol className="overflow-hidden rounded-xl border border-gray-200 bg-surface">
            {day.groups.map((group) => (
              <GroupLine key={group.id} group={group} nameOf={nameOf} />
            ))}
          </ol>
        </section>
      ))}
    </div>
  );
}

function daySummary(day: FeedDay, partial: boolean): string {
  const parts = [`${day.actions}${partial ? "+" : ""} ${day.actions === 1 && !partial ? "action" : "actions"}`];
  parts.push(`${day.people} ${day.people === 1 ? "person" : "people"}`);
  if (day.tasks > 0) parts.push(`${day.tasks} ${day.tasks === 1 ? "task" : "tasks"}`);
  if (day.failed === 0) parts.push("no failures");
  return parts.join(" · ");
}

function GroupLine({ group, nameOf }: { group: FeedGroup; nameOf: (email: string) => string }) {
  const [open, setOpen] = useState(false);
  const single = group.rows.length === 1 ? group.rows[0] : null;
  const opens = !single || hasDetails(single);
  const name = nameOf(group.username);
  return (
    <li className="border-t border-gray-100 first:border-t-0">
      <div className="flex gap-3 px-4 py-3">
        <time dateTime={group.newest.toISOString()} className="w-[60px] shrink-0 pt-0.5 text-[13px] tabular-nums text-gray-500 tablet:w-[88px]">
          {/* A phone has room for the line's last time only. */}
          <span className="tablet:hidden">{group.newest.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}</span>
          <span className="hidden tablet:inline">{timeRange(group)}</span>
        </time>
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <p className="flex flex-wrap items-center gap-x-2 gap-y-1">
            <span
              aria-hidden="true"
              className="grid h-[22px] w-[22px] shrink-0 place-items-center rounded-full text-[10px] font-bold text-white"
              style={{ background: personColor(group.username) }}
            >
              {personInitials(name)}
            </span>
            <span className="text-sm font-semibold text-gray-900" title={group.username}>
              {name}
            </span>
            {group.target.issueKey ? (
              <Link to={anyProjectTaskPath(group.target.issueKey)} className="text-sm font-semibold text-blue-700 hover:underline">
                {group.target.issueKey}
              </Link>
            ) : (
              <span className="text-sm text-gray-600">{group.target.label}</span>
            )}
            {group.rows.length > 1 && (
              <span className="rounded-md bg-gray-100 px-1.5 text-xs font-medium leading-5 text-gray-700">{group.rows.length} events</span>
            )}
            {group.failed > 0 && (
              <span className="inline-flex items-center gap-1 rounded-md bg-red-100 px-1.5 text-xs font-semibold leading-5 text-red-800">
                <AlertTriangle className="h-3 w-3" aria-hidden="true" />
                {group.rows.length > 1 ? `${group.failed} failed` : "Failed"}
              </span>
            )}
          </p>
          <p className="text-[13px] text-gray-700 [overflow-wrap:anywhere]">{describe(group)}</p>
        </div>
        {opens && (
          <button
            type="button"
            aria-expanded={open}
            aria-label={single ? "Show details" : `Show the ${group.rows.length} events`}
            onClick={() => setOpen((v) => !v)}
            className="grid h-[var(--ctrl-h)] w-[var(--ctrl-h)] shrink-0 place-items-center self-start rounded-lg text-gray-500 hover:bg-gray-100 hover:text-gray-900"
          >
            <ChevronDown className={cn("h-4 w-4 transition-transform", open && "rotate-180")} aria-hidden="true" />
          </button>
        )}
      </div>
      {open && (
        <div className="border-t border-gray-100 bg-surface-2 px-4 py-2 tablet:pl-[116px]">
          {single ? <RowDetails row={single} /> : <GroupRows group={group} />}
        </div>
      )}
    </li>
  );
}

function hasDetails(row: AuditLogEntry): boolean {
  return row.warnings.length > 0 || (!!row.context && Object.keys(row.context).length > 0);
}

function GroupRows({ group }: { group: FeedGroup }) {
  return (
    <ul className="flex flex-col">
      {group.rows.map((row) => {
        const summary = cleanSummary(row, group.target);
        return (
          <li key={row.id} className="flex gap-3 py-1.5 text-[13px]">
            <time dateTime={row.timestamp} className="shrink-0 tabular-nums text-gray-500">
              {new Date(row.timestamp).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" })}
            </time>
            <span className={cn("min-w-0 [overflow-wrap:anywhere]", row.outcome === "SUCCESS" ? "text-gray-700" : "font-medium text-red-700")}>
              {actionLabel(row.action)}
              {summary && <span className="text-gray-500">: {summary}</span>}
              {row.outcome !== "SUCCESS" && " — failed"}
            </span>
          </li>
        );
      })}
    </ul>
  );
}

function RowDetails({ row }: { row: AuditLogEntry }) {
  return (
    <div className="flex flex-col gap-2 py-1 text-xs">
      {row.warnings.length > 0 && (
        <ul className="flex flex-col gap-0.5 text-amber-800">
          {row.warnings.map((warning, i) => (
            <li key={i} className="flex items-start gap-1.5">
              <AlertTriangle className="mt-0.5 h-3 w-3 shrink-0" aria-hidden="true" />
              {warning}
            </li>
          ))}
        </ul>
      )}
      {row.context && Object.keys(row.context).length > 0 && (
        <dl className="grid grid-cols-[max-content_minmax(0,1fr)] gap-x-3 gap-y-1">
          {Object.entries(row.context).map(([key, value]) => (
            <div key={key} className="contents">
              <dt className="text-gray-500">{key}</dt>
              <dd className="font-mono text-gray-700 [overflow-wrap:anywhere]">{value}</dd>
            </div>
          ))}
        </dl>
      )}
    </div>
  );
}
