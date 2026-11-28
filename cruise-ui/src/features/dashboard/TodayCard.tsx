import { useMemo } from "react";
import { Link } from "react-router-dom";
import { buildFeed, describe, timeRange } from "@/features/audit/feed";
import { personColor, personInitials } from "@/shared/people";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { anyProjectTaskPath, projectPath, useProjectKey } from "@/shared/routes";
import { Skeleton } from "@/shared/ui/Skeleton";
import type { AuditPage } from "./api";
import { SectionError } from "./SectionError";

/** How many lines the card shows; the audit log has the rest. */
const LINES = 6;

/**
 * Today's activity in a few lines: each person's actions on one task (or one part of the portal) folded into a line, as the
 * audit log folds them. A manager sees everybody's, anybody else their own.
 */
export function TodayCard({
  page,
  error,
  onRetry,
  isManager,
  nameOf,
}: {
  page: AuditPage | undefined;
  error: unknown;
  onRetry: () => void;
  isManager: boolean;
  nameOf: (email: string) => string;
}) {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  const today = useMemo(() => {
    if (!page) return null;
    const day = buildFeed(page.items)[0];
    return day && new Date(day.date).toDateString() === new Date().toDateString() ? day : null;
  }, [page]);

  if (error && !page) return <SectionError what="today's activity" error={error} onRetry={onRetry} />;

  const more = page ? page.totalElements > page.items.length : false;
  const groups = today?.groups ?? [];
  return (
    <section aria-labelledby="dash-today" className="overflow-hidden rounded-xl border border-gray-200 bg-surface">
      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 border-b border-gray-100 px-4 py-3.5">
        <h2 id="dash-today" className="text-[15px] font-semibold leading-[22px] text-gray-900">
          Today
          {today && (
            <span className="font-normal text-gray-500">
              {" "}
              · {today.actions}
              {more ? "+" : ""} {today.actions === 1 && !more ? "action" : "actions"}
              {isManager ? `, ${today.people} ${today.people === 1 ? "person" : "people"}` : ", yours"}
            </span>
          )}
        </h2>
        <Link to={projectPath(orgSlug, projectKey, "audit")} className="text-[13px] font-medium text-blue-700 hover:underline">
          Open audit log
        </Link>
      </div>
      {!page ? (
        <div className="flex flex-col gap-3 px-4 py-3.5" aria-busy="true" aria-label="Loading today's activity">
          {Array.from({ length: 3 }).map((_, i) => (
            <Skeleton key={i} className="h-10 w-full" />
          ))}
        </div>
      ) : groups.length === 0 ? (
        <p className="px-4 py-4 text-sm text-gray-500">{isManager ? "Nobody has done anything here yet today." : "You have done nothing here yet today."}</p>
      ) : (
        <ul>
          {groups.slice(0, LINES).map((group) => {
            const name = nameOf(group.username);
            return (
              <li key={group.id} className="flex gap-3 border-t border-gray-100 px-4 py-3 first:border-t-0">
                <span
                  aria-hidden="true"
                  className="grid h-7 w-7 shrink-0 place-items-center rounded-full text-[11px] font-bold text-white"
                  style={{ background: personColor(group.username) }}
                >
                  {personInitials(name)}
                </span>
                <div className="min-w-0 flex-1">
                  <p className="text-sm text-gray-900">
                    {group.target.issueKey ? (
                      <Link to={anyProjectTaskPath(group.target.issueKey)} className="font-semibold text-blue-700 hover:underline">
                        {group.target.issueKey}
                      </Link>
                    ) : (
                      <span className="font-semibold">{group.target.label}</span>
                    )}
                    <span title={group.username}> · {name}</span>
                    {/* A phone has room for the line's last time only, and in the line. */}
                    <span className="text-xs text-gray-500 tablet:hidden">
                      {" "}
                      · {group.newest.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}
                    </span>
                    {group.failed > 0 && <span className="font-semibold text-red-700"> · {group.rows.length > 1 ? `${group.failed} failed` : "failed"}</span>}
                  </p>
                  <p className="mt-0.5 text-[13px] text-gray-600 [overflow-wrap:anywhere]">{describe(group)}</p>
                </div>
                <time dateTime={group.newest.toISOString()} className="hidden shrink-0 whitespace-nowrap text-xs tabular-nums text-gray-500 tablet:block">
                  {timeRange(group)}
                </time>
              </li>
            );
          })}
          {groups.length > LINES && (
            <li className="border-t border-gray-100 px-4 py-2.5 text-[13px] text-gray-500">
              {groups.length - LINES} more in the{" "}
              <Link to={projectPath(orgSlug, projectKey, "audit")} className="font-medium text-blue-700 hover:underline">
                audit log
              </Link>
            </li>
          )}
        </ul>
      )}
    </section>
  );
}
