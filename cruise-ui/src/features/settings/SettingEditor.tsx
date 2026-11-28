import { Combobox } from "@/shared/ui/Combobox";
import { deliveryApi } from "@/features/delivery/api";
import { JiraStatusMapEditor } from "@/features/delivery/JiraStatusMapEditor";
import { BugStatusMapEditor } from "@/features/delivery/BugStatusMapEditor";
import { PhasesByIssueTypeEditor } from "@/features/delivery/PhasesByIssueTypeEditor";
import { CloseByRoleEditor } from "@/features/delivery/CloseByRoleEditor";
import { ModelsByPhaseEditor } from "@/features/delivery/ModelsByPhaseEditor";
import { EngineAuthEditor } from "@/features/delivery/EngineAuthEditor";
import { JiraProjectSelect, JiraReadyStatusSelect } from "@/features/delivery/JiraSelects";
import { GithubUserSelect } from "@/features/delivery/GithubUserSelect";
import { splitLogins } from "@/features/delivery/githubLogins";
import { RepoReviewersEditor } from "@/features/delivery/RepoReviewersEditor";
import { ExecutorSelect } from "@/features/delivery/ExecutorSelect";
import { keyText } from "./fieldMeta";
import { RestrictedIntegrationsEditor } from "./RestrictedIntegrationsEditor";
import { ModelNamesEditor } from "./ModelNamesEditor";
import { NotificationsValueEditor } from "./notifications/NotificationsValueEditor";
import { Lock } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { minToMs, msToMin, optionBlocked, optionIncomplete, parseJson, type RelatedValues } from "./values";

/**
 * The editor of one key, chosen by the page's `editor` for it: the custom editors of the old Settings page for the keys
 * that had one — status maps, phases per issue type, models per phase, engine auth, reviewers, executors, the Jira
 * pickers, the labels combobox —, the list of an engine's model names, and a plain field for the rest. It edits [value], a stored string, and never saves.
 */
export function SettingEditor({
  settingKey,
  editor,
  value,
  onChange,
  related,
  id,
}: {
  settingKey: string;
  editor: string;
  value: string;
  onChange: (value: string) => void;
  related: RelatedValues;
  /** The field's id, for its label. */
  id: string;
}) {
  const text = keyText(settingKey);
  switch (editor) {
    case "CUSTOM:models-by-phase":
      return <ModelsByPhaseEditor value={value} onChange={onChange} />;
    case "CUSTOM:engine-auth":
      return <EngineAuthEditor value={value} onChange={onChange} />;
    case "CUSTOM:executor":
      return (
        <ExecutorSelect
          value={value}
          onChange={onChange}
          phases={settingKey === "delivery.implement-executor" ? ["IMPLEMENT"] : ["RESEARCH", "DESIGN", "PLAN"]}
        />
      );
    case "CUSTOM:jira-project":
      return <JiraProjectSelect value={value} onChange={onChange} />;
    case "CUSTOM:jira-ready-status":
      return <JiraReadyStatusSelect value={value} project={related.jiraProjectKey} onChange={onChange} />;
    case "CUSTOM:jira-status-map":
      return (
        <div className="space-y-2">
          {/* The pair is easy to misread: a filled-in map looks like it is working even when nothing in it is applied. */}
          {!related.autoTransitions && (
            <p className="text-xs text-amber-700">Auto Jira transitions is off — none of these statuses are being set.</p>
          )}
          <JiraStatusMapEditor value={value} onChange={onChange} project={related.jiraProjectKey} />
        </div>
      );
    case "CUSTOM:phases-by-issue-type":
      return <PhasesByIssueTypeEditor value={value} onChange={onChange} />;
    case "CUSTOM:close-by-role":
      return <CloseByRoleEditor value={value} onChange={onChange} />;
    case "CUSTOM:repo-reviewers":
      return <RepoReviewersEditor value={value} onChange={onChange} />;
    case "CUSTOM:bug-status-map":
      return <BugStatusMapEditor value={value} onChange={onChange} project={related.jiraProjectKey} />;
    case "CUSTOM:github-users":
      // Stored as before — one comma-separated string; every reader trims and drops blanks.
      return <GithubUserSelect value={splitLogins(value)} onChange={(next) => onChange(next.join(", "))} />;
    case "CUSTOM:integrations":
      return <RestrictedIntegrationsEditor value={value} onChange={onChange} />;
    case "CUSTOM:model-names":
      return <ModelNamesEditor value={value} onChange={onChange} id={id} />;
    case "CUSTOM:notifications":
      // A project's own Notifications section edits it in full; anywhere else, what it holds and its JSON.
      return <NotificationsValueEditor value={value} onChange={onChange} id={id} />;
    case "CUSTOM:jira-label":
      // Searched and paged on the server; typing a label that is not listed stays allowed.
      return (
        <Combobox
          value={value}
          onChange={onChange}
          placeholder="No label"
          noun="labels"
          queryKey="jira-labels"
          fetchPage={(query, page) => deliveryApi.jiraLabels(query, page)}
        />
      );
    case "TOGGLE":
      return (
        <label className="inline-flex items-center gap-2 cursor-pointer">
          <input
            id={id}
            type="checkbox"
            checked={value === "true"}
            onChange={(e) => onChange(e.target.checked ? "true" : "false")}
            className="h-4 w-4 rounded border-gray-300 text-blue-700 focus:ring-blue-500"
          />
          <span className="text-sm text-gray-600">{value === "true" ? "Enabled" : "Disabled"}</span>
        </label>
      );
    case "NUMBER":
      return (
        <input
          id={id}
          type="number"
          min={text.min}
          value={value}
          onChange={(e) => onChange(e.target.value)}
          placeholder={text.placeholder}
          className="input max-w-xs"
        />
      );
    case "MINUTES_FROM_MS":
      return (
        <div className="flex items-center gap-2">
          <input
            id={id}
            type="number"
            step="any"
            min={0}
            value={msToMin(value)}
            onChange={(e) => onChange(minToMs(e.target.value))}
            className="input max-w-xs"
          />
          <span className="text-sm text-gray-500">min</span>
        </div>
      );
    case "SECRET":
      return (
        <input
          id={id}
          type="password"
          autoComplete="new-password"
          value={value}
          onChange={(e) => onChange(e.target.value)}
          placeholder={text.placeholder ?? "Paste the new value"}
          className="input"
        />
      );
    case "MULTISELECT": {
      const parsed = parseJson(value);
      const selected = Array.isArray(parsed) ? parsed.map(String) : [];
      if (!text.options) break;
      return (
        <div className="space-y-2">
          {text.options.map((option) => {
            const checked = selected.includes(option.value);
            // An option that cannot work yet is not offered, and says why; one picked earlier can always be taken off.
            const why = checked ? optionIncomplete(settingKey, option.value, related) : optionBlocked(settingKey, option.value, related);
            const locked = why !== null && !checked;
            const whyId = `${id}-${option.value}-why`;
            return (
              <label
                key={option.value}
                className={cn(
                  "flex items-start gap-2.5 rounded-md border border-gray-200 p-2.5",
                  locked ? "cursor-not-allowed bg-gray-50" : "cursor-pointer hover:bg-gray-50",
                )}
              >
                <input
                  type="checkbox"
                  className="mt-0.5"
                  checked={checked}
                  disabled={locked}
                  aria-describedby={why ? whyId : undefined}
                  onChange={() =>
                    onChange(JSON.stringify(checked ? selected.filter((v) => v !== option.value) : [...selected, option.value]))
                  }
                />
                <span>
                  <span className={cn("block text-sm", locked ? "text-gray-500" : "text-gray-900")}>{option.label}</span>
                  <span className="block text-xs text-gray-500">{option.hint}</span>
                  {why && (
                    <span id={whyId} className="mt-1 flex items-start gap-1.5 text-xs font-medium text-amber-800 dark:text-amber-300">
                      <Lock className="mt-px h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                      <span>{why}</span>
                    </span>
                  )}
                </span>
              </label>
            );
          })}
        </div>
      );
    }
    case "TEXT":
      if (text.choices) {
        return (
          <select id={id} value={value} onChange={(e) => onChange(e.target.value)} className="input max-w-xs">
            {/* A stored value that is none of the choices stays visible, so saving does not change it unasked. */}
            {!text.choices.some((choice) => choice.value === value) && <option value={value}>{value || "—"}</option>}
            {text.choices.map((choice) => (
              <option key={choice.value} value={choice.value}>
                {choice.label}
              </option>
            ))}
          </select>
        );
      }
      return (
        <input
          id={id}
          type={text.email ? "email" : "text"}
          value={value}
          onChange={(e) => onChange(e.target.value)}
          placeholder={text.placeholder}
          className="input"
        />
      );
  }
  // JSON, and any editor this page does not know: the stored text as it is.
  return (
    <textarea
      id={id}
      value={value}
      onChange={(e) => onChange(e.target.value)}
      spellCheck={false}
      rows={Math.min(24, Math.max(4, value.split("\n").length + 1))}
      placeholder={editor === "JSON" ? "Enter valid JSON…" : undefined}
      className="input font-mono text-xs resize-y"
    />
  );
}
