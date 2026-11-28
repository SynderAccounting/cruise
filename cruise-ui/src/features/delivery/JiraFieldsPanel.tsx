import { useState } from "react";
import { Search } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { useJiraFields } from "./hooks";

/**
 * Reference for the custom-field ids the portal reads — resolved against a REAL ISSUE.
 *
 * It used to ask for a project and read its create screens, which could not see the fields anyone
 * actually comes here for: a tab like "Technical details" is filled in after creation, so create-meta
 * never listed it. Reading one issue with `?expand=names` shows every field it has, its id, and what
 * is currently in it — which is also how you confirm you picked the right id before pasting it into
 * the settings above.
 */
export function JiraFieldsPanel({ issueKeyHint }: { issueKeyHint?: string }) {
  const [target, setTarget] = useState("");
  const [asked, setAsked] = useState<string | null>(null);
  const [filter, setFilter] = useState("");
  const { data, isFetching, error, refetch } = useJiraFields(asked ?? "", asked !== null);

  const load = () => {
    const key = target.trim().replace(/^["']|["']$/g, "").toUpperCase();
    if (!key) return;
    if (asked === key) refetch();
    else setAsked(key);
  };

  const message = (error as { response?: { data?: { message?: string } } } | null)?.response?.data?.message;
  const needle = filter.trim().toLowerCase();
  const fields = (data?.fields ?? []).filter(
    (f) =>
      !needle ||
      f.name.toLowerCase().includes(needle) ||
      f.id.toLowerCase().includes(needle) ||
      (f.preview ?? "").toLowerCase().includes(needle),
  );

  return (
    <div className="rounded-lg border border-gray-200 bg-gray-50/60 p-4">
      <div className="text-sm font-medium text-gray-800">Jira fields of an issue</div>
      <p className="mt-0.5 mb-3 text-xs text-gray-500">
        Every field on one issue, with its id and current value. Custom-field ids differ per Jira instance —
        look one up here, on an issue that actually has the field filled in, before using it in the settings
        above.
      </p>

      <div className="mb-3 flex gap-2">
        {/* Free text on purpose: the point is to name an issue you can see in Jira, and the panel is a
            diagnostic — a mistyped key should show Jira's own 404, not be prevented. */}
        <input
          className="input max-w-[16rem] flex-1 font-mono"
          value={target}
          onChange={(e) => setTarget(e.target.value)}
          onKeyDown={(e) => e.key === "Enter" && load()}
          placeholder={issueKeyHint ? `${issueKeyHint}-38` : "ACME-38"}
          aria-label="Jira issue key"
        />
        <button
          type="button"
          onClick={load}
          disabled={!target.trim() || isFetching}
          className="rounded-lg bg-blue-600 px-3 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {isFetching ? "Loading…" : "Load fields"}
        </button>
      </div>

      {error && (
        <p className="mb-3 rounded border border-red-200 bg-red-50 px-2.5 py-2 text-xs text-red-700">
          {message ?? "Could not read that issue."}
        </p>
      )}

      {data && (
        <>
          <div className="mb-4">
            <div className="mb-1 text-xs font-medium text-gray-600">
              Fields the portal reads, on <span className="font-mono">{data.issueKey}</span>
              {data.summary && <span className="font-normal text-gray-400"> · {data.summary}</span>}
            </div>
            <div className="relative overflow-x-auto rounded border border-gray-200 bg-surface">
              <table className="w-full text-xs">
                <tbody className="divide-y divide-gray-100">
                  {data.portalFields.map((ref) => (
                    <tr key={ref.fieldId}>
                      <td className="px-2.5 py-1.5 text-gray-700">{ref.purpose}</td>
                      <td className="px-2.5 py-1.5 font-mono text-gray-500">{ref.fieldId}</td>
                      <td className="px-2.5 py-1.5">
                        {/* Three answers, not two: a field can exist on the issue and simply be empty,
                            which is not the same problem as the id being wrong. */}
                        {!ref.nameInProject ? (
                          <span className="text-red-700">✗ not on this issue</span>
                        ) : ref.hasValue ? (
                          <span className="text-green-700">✓ {ref.nameInProject}</span>
                        ) : (
                          <span className="text-amber-700">○ {ref.nameInProject} — empty here</span>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>

          <div className="mb-1 flex items-center justify-between">
            <span className="text-xs font-medium text-gray-600">All fields · {data.fields.length}</span>
            <div className="relative">
              <Search className="pointer-events-none absolute left-2 top-1.5 h-3.5 w-3.5 text-gray-400" />
              <input
                className="input h-7 max-w-[12rem] pl-7 text-xs"
                value={filter}
                onChange={(e) => setFilter(e.target.value)}
                placeholder="Filter by name, id or value"
              />
            </div>
          </div>
          <div className="max-h-72 overflow-auto rounded border border-gray-200 bg-surface">
            <table className="w-full text-xs">
              <thead className="sticky top-0 bg-gray-50">
                <tr className="text-left text-gray-500">
                  <th className="px-2.5 py-1.5 font-medium">Name</th>
                  <th className="px-2.5 py-1.5 font-medium">Id</th>
                  <th className="px-2.5 py-1.5 font-medium">Value on this issue</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-gray-100">
                {fields.map((f) => (
                  <tr key={f.id} className={cn(f.custom && "bg-amber-50/40")}>
                    <td className="px-2.5 py-1.5 align-top text-gray-800">{f.name}</td>
                    <td className="px-2.5 py-1.5 align-top font-mono text-gray-500">{f.id}</td>
                    <td className="px-2.5 py-1.5 align-top text-gray-600">
                      {f.preview ?? <span className="text-gray-300">empty</span>}
                    </td>
                  </tr>
                ))}
                {fields.length === 0 && (
                  <tr>
                    <td colSpan={3} className="px-2.5 py-3 text-center text-gray-400">
                      Nothing matches the filter.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
          <p className="mt-1.5 text-[11px] text-gray-400">
            Custom fields are highlighted. This is what the issue itself carries — a field the issue does not
            have will not appear, even if the project defines it.
          </p>
        </>
      )}
    </div>
  );
}
