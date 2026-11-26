import { useJiraProjects, useJiraStatuses } from "./hooks";
import { StatusesNote } from "./StatusMapEditor";

/** Dropdown of real Jira projects for the project-key setting; falls back to free-text if Jira is unreachable. */
export function JiraProjectSelect({
  value,
  onChange,
  disabled,
}: {
  value: string;
  onChange: (value: string) => void;
  disabled?: boolean;
}) {
  const { data: projects = [], isLoading } = useJiraProjects();
  if (!isLoading && projects.length === 0) {
    // Jira unreachable / no projects visible — don't trap the user; let them type the key.
    return (
      <input
        className="input"
        value={value}
        disabled={disabled}
        onChange={(e) => onChange(e.target.value)}
        placeholder="Project key (e.g. AIS)"
      />
    );
  }
  return (
    <select className="input" value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)}>
      {!projects.some((p) => p.key === value) && <option value={value}>{value || "Select a project…"}</option>}
      {projects.map((p) => (
        <option key={p.key} value={p.key}>
          {p.key} — {p.name}
        </option>
      ))}
    </select>
  );
}

/**
 * Dropdown of the statuses of [project] — the key on the page, saved or not yet; free text while there are none, with why
 * under it.
 */
export function JiraReadyStatusSelect({
  value,
  project,
  onChange,
  disabled,
}: {
  value: string;
  project: string;
  onChange: (value: string) => void;
  disabled?: boolean;
}) {
  const key = project.trim();
  const { data: statuses = [], isLoading, error } = useJiraStatuses(key);
  if (key === "" || error || (!isLoading && statuses.length === 0)) {
    return (
      <div className="space-y-1">
        <input
          className="input"
          value={value}
          disabled={disabled}
          onChange={(e) => onChange(e.target.value)}
          placeholder="Status name"
        />
        <StatusesNote project={key} error={error} />
      </div>
    );
  }
  return (
    <select className="input" value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)}>
      {!statuses.includes(value) && <option value={value}>{value || "Select a status…"}</option>}
      {statuses.map((s) => (
        <option key={s} value={s}>
          {s}
        </option>
      ))}
    </select>
  );
}
