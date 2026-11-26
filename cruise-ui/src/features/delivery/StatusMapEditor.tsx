import { useMemo } from "react";
import { Info } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useJiraStatuses } from "./hooks";
import { Tooltip } from "@/shared/ui/Tooltip";

/** One step of a workflow the project may name a Jira status for: the key it is stored under, and how the row reads. */
export interface StatusRow {
  key: string;
  label: string;
  tip: string;
}

/** The stored JSON as an object of names; anything unreadable reads as nothing named. */
function parse(json: string): Record<string, unknown> {
  try {
    const value: unknown = JSON.parse(json || "{}");
    return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}

/**
 * One Jira status per step, each chosen by the project from the statuses of its Jira project [project] — the key on the
 * page, saved or not yet. Nothing is filled in for it: workflows differ, so a step left as "Not set" names no status and the
 * portal skips it, leaving the issue where it is. A name the editor has no row for is kept as it was saved. Without the
 * statuses — no key yet, or Jira refused — the names are typed, and the editor says why.
 */
export function StatusMapEditor({
  rows,
  value,
  onChange,
  disabled,
  project,
}: {
  rows: StatusRow[];
  value: string;
  onChange: (json: string) => void;
  disabled?: boolean;
  project: string;
}) {
  const key = project.trim();
  const { data: statuses = [], error } = useJiraStatuses(key);
  const stored = useMemo(() => parse(value), [value]);
  const hasStatuses = key !== "" && statuses.length > 0 && !error;

  const named = (key: string): string => {
    const status = stored[key];
    return typeof status === "string" ? status : "";
  };
  const setRow = (key: string, status: string) => {
    const next = { ...stored };
    if (status) next[key] = status;
    else delete next[key];
    onChange(JSON.stringify(next));
  };

  return (
    <div className="space-y-2">
      {rows.map(({ key, label, tip }) => {
        const current = named(key);
        // Keep a saved-but-unknown status selectable so it isn't silently dropped.
        const options = current && !statuses.includes(current) ? [current, ...statuses] : statuses;
        return (
          <div key={key} className="flex items-center gap-3">
            <span className="flex w-56 shrink-0 items-center gap-1.5 text-sm text-gray-600">
              <Tooltip content={tip} side="right">
                <Info className="h-3.5 w-3.5 cursor-help text-gray-400" />
              </Tooltip>
              {label}
            </span>
            {hasStatuses ? (
              <select className="input" value={current} disabled={disabled} onChange={(e) => setRow(key, e.target.value)}>
                <option value="">Not set</option>
                {options.map((s) => (
                  <option key={s} value={s}>
                    {s}
                  </option>
                ))}
              </select>
            ) : (
              <input
                className="input"
                value={current}
                disabled={disabled}
                placeholder="Not set"
                onChange={(e) => setRow(key, e.target.value)}
              />
            )}
          </div>
        );
      })}
      <p className="text-xs text-gray-500">A step with no status is skipped: the issue stays where it is.</p>
      <StatusesNote project={key} error={error} />
    </div>
  );
}

/**
 * Why a status picker has no list to offer, under it: no Jira project key on the page yet — not a fault, a step still to
 * take — or what Jira said when asked for the key's statuses. Nothing while the list is there.
 */
export function StatusesNote({ project, error }: { project: string; error: unknown }) {
  if (!project) {
    return <p className="text-xs text-gray-500">Choose the Jira project key to pick from its statuses; until then, type their names.</p>;
  }
  if (!error) return null;
  return (
    <p className="text-xs text-red-700">
      {apiErrorMessage(error, `Could not list the statuses of ${project}.`)} Type the status names meanwhile.
    </p>
  );
}
