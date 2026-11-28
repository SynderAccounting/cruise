import { useMemo, useState } from "react";
import { Plus, Trash2 } from "lucide-react";
import { GithubUserSelect } from "./GithubUserSelect";
import { splitLogins } from "./githubLogins";
import { useAvailableRepos } from "./hooks";

/**
 * The stored map, tolerant of what a hand-edited setting can hold. A value written as one string
 * (`{"core": "alice, bob"}`) is read as the list it meant — the backend's own reader would throw on it —
 * and anything else edits down to an empty map rather than blocking the screen.
 */
function parseValue(json: string): Record<string, string[]> {
  let parsed: unknown;
  try {
    parsed = JSON.parse(json || "{}");
  } catch {
    return {};
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return {};
  const out: Record<string, string[]> = {};
  for (const [repo, logins] of Object.entries(parsed as Record<string, unknown>)) {
    if (Array.isArray(logins)) {
      out[repo] = logins.filter((l): l is string => typeof l === "string");
    } else if (typeof logins === "string") {
      out[repo] = splitLogins(logins);
    }
  }
  return out;
}

/**
 * Who reviews each repository's pull requests when a task enters Review.
 *
 * A row with nobody in it is not configuration — it says "ask nobody", which deleting the row says more
 * clearly — so a row being filled in lives only in this component's state and never reaches the saved JSON.
 */
export function RepoReviewersEditor({
  value,
  onChange,
  disabled,
}: {
  value: string;
  onChange: (json: string) => void;
  disabled?: boolean;
}) {
  const map = useMemo(() => parseValue(value), [value]);
  const { data: repos = [] } = useAvailableRepos();
  const [pending, setPending] = useState<string[]>([]);
  const [newRepo, setNewRepo] = useState("");

  const rows = [...Object.keys(map), ...pending.filter((r) => !(r in map))];
  const known = (repo: string) => rows.some((r) => r.toLowerCase() === repo.toLowerCase());
  const untouched = repos.filter((r) => !known(r));

  const commit = (next: Record<string, string[]>) =>
    onChange(JSON.stringify(Object.fromEntries(Object.entries(next).filter(([, l]) => l.length > 0))));

  const setRow = (repo: string, logins: string[]) => commit({ ...map, [repo]: logins });

  const addRow = () => {
    const repo = newRepo.trim();
    if (!repo || known(repo)) return;
    setPending([...pending, repo]);
    setNewRepo("");
  };

  const removeRow = (repo: string) => {
    setPending(pending.filter((r) => r !== repo));
    commit(Object.fromEntries(Object.entries(map).filter(([r]) => r !== repo)));
  };

  // Repositories the pipeline works on that nobody has given reviewers. This is the only source there is,
  // so an omission here means the portal asks nobody when that repository's task enters Review — visible
  // where the omission can be fixed, rather than later in one task's log.
  const unconfigured = repos.filter((r) => !map[r] && !rows.some((row) => row.toLowerCase() === r.toLowerCase()));

  return (
    <div className="space-y-2">
      {rows.length === 0 && (
        <p className="text-xs text-gray-500">
          No repository has its own reviewers yet — nobody will be asked to review when a task enters Review.
        </p>
      )}

      {rows.map((repo) => (
        <div key={repo} className="flex items-start gap-2">
          <span className="w-40 flex-shrink-0 pt-2 text-sm font-medium text-gray-700 truncate" title={repo}>
            {repo}
          </span>
          <div className="flex-1">
            <GithubUserSelect
              value={map[repo] ?? []}
              onChange={(next) => setRow(repo, next)}
              disabled={disabled}
            />
          </div>
          {!disabled && (
            <button
              type="button"
              onClick={() => removeRow(repo)}
              title={`Remove ${repo}`}
              className="mt-2 text-gray-400 hover:text-red-700"
            >
              <Trash2 className="w-4 h-4" />
            </button>
          )}
        </div>
      ))}

      {unconfigured.length > 0 && (
        <p className="rounded-md border border-amber-200 bg-amber-50 px-2 py-1.5 text-[11px] leading-snug text-amber-800">
          No reviewers for {unconfigured.join(", ")} — a task entering Review in {unconfigured.length === 1 ? "it" : "them"}{" "}
          gets nobody asked. Add {unconfigured.length === 1 ? "it" : "them"} below, or approve those pull requests
          yourself.
        </p>
      )}

      {!disabled && (
        <div className="flex items-center gap-2 pt-1">
          {/* A repository the portal has not cloned can still be named: the map is configuration, not a
              mirror of what is on disk. */}
          <input
            type="text"
            list="repo-reviewers-repos"
            value={newRepo}
            onChange={(e) => setNewRepo(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") {
                e.preventDefault();
                addRow();
              }
            }}
            placeholder="Repository name…"
            className="input w-60 text-sm"
          />
          <datalist id="repo-reviewers-repos">
            {untouched.map((r) => (
              <option key={r} value={r} />
            ))}
          </datalist>
          <button
            type="button"
            onClick={addRow}
            disabled={!newRepo.trim() || known(newRepo.trim())}
            className="inline-flex items-center gap-1 rounded-lg border border-gray-200 px-2 py-1.5 text-xs text-gray-700 hover:bg-gray-50 disabled:opacity-50"
          >
            <Plus className="w-3.5 h-3.5" /> Add repository
          </button>
        </div>
      )}
    </div>
  );
}
