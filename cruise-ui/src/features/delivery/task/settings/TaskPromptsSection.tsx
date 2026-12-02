import { useState } from "react";
import { Link } from "react-router-dom";
import { AlertTriangle, RefreshCw } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { projectPath, useProjectKey } from "@/shared/routes";
import { Tooltip } from "@/shared/ui/Tooltip";
import { cn } from "@/shared/ui/utils";
import { keyText } from "@/features/settings/fieldMeta";
import { useTaskPromptRun } from "@/features/prompts/hooks";
import { PromptTextModal } from "@/features/prompts/PromptTextModal";
import { formatWhen, runLabel, runTemplates } from "@/features/prompts/text";
import { PROJECT_SECTION } from "@/features/settings/workspace/sections";
import { useEngines } from "../../hooks";
import type { TaskSession } from "./api";
import { useTaskSessions, useTaskSettings } from "./hooks";
import { engineModelText } from "./text";
import { TaskPromptTemplates } from "./TaskPromptTemplates";

/** Who ran a session: "Local", or the agent's name for an external one. */
function runnerText(run: TaskSession): string | null {
  if (run.runner === "EXTERNAL") return run.agent ? `Agent ${run.agent}` : "External agent";
  return run.runner === "LOCAL" ? "Local" : null;
}

function Chip({ children, className }: { children: React.ReactNode; className?: string }) {
  return <span className={cn("whitespace-nowrap rounded-full bg-gray-100 px-2 py-0.5 text-xs text-gray-700", className)}>{children}</span>;
}

/**
 * The Settings tab's Prompts section: every run of the task, newest first — what ran, in which repository, when, on which
 * engine and model, which version of the task's settings, which template of which level and version each part came from,
 * and what differed from that version at launch — and the exact prompt of one in a dialog, with Copy.
 */
export function TaskPromptsSection({ taskId, projectName }: { taskId: string; projectName: string }) {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  const phone = useShellMode() === "phone";
  const { hasRole } = useAuth();
  // The project's prompts themselves are a manager's, the project manager's or the project's lead's; everybody else sees
  // them here, as applied.
  const canSeeProjectPrompts = hasRole("MANAGER") || hasRole("PROJECT_MANAGER") || hasRole("LEAD");
  const { data: runs, error, isLoading, refetch } = useTaskSessions(taskId);
  const { data: engines = [] } = useEngines();
  const { data: settings } = useTaskSettings(taskId);
  const [open, setOpen] = useState<TaskSession | null>(null);
  const detail = useTaskPromptRun(taskId, open?.executionId ?? null);
  const engineText = (run: TaskSession) => (run.engine ? engineModelText(run.engine, run.model, run.reportedModel, engines) : null);

  return (
    <section className="overflow-hidden rounded-xl border border-border bg-surface">
      <h3 className="border-b border-border-soft px-4 py-2.5 text-[13px] font-semibold text-fg">Prompts</h3>
      {(settings?.canEditPrompts || settings?.canReadPrompts) && <TaskPromptTemplates taskId={taskId} settings={settings} projectName={projectName} />}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border-soft px-4 py-3">
        <p className="text-sm text-fg-2">The exact prompt each session of this task started with, newest first.</p>
        {canSeeProjectPrompts && (
          <Link to={projectPath(orgSlug, projectKey, "settings", `section=${PROJECT_SECTION.prompts}`)} className={cn("text-[13px] font-medium text-link hover:underline", phone && "flex min-h-11 items-center")}>
            This project's prompts
          </Link>
        )}
      </div>
      {isLoading ? (
        <p className="flex items-center justify-center gap-2 p-6 text-sm text-muted">
          <RefreshCw className="h-4 w-4 animate-spin" /> Loading the prompts…
        </p>
      ) : error && !runs ? (
        <div className="p-6 text-center text-sm">
          <p className="flex items-center justify-center gap-2 whitespace-pre-line text-changed">
            <AlertTriangle className="h-4 w-4" />
            {apiErrorMessage(error, "Could not load the prompts")}
          </p>
          <button
            type="button"
            onClick={() => void refetch()}
            className={cn("mt-3 inline-flex items-center gap-1.5 rounded-lg border border-border px-3 text-xs font-medium text-fg-2 hover:bg-surface-2", phone ? "min-h-11" : "py-1.5")}
          >
            <RefreshCw className="h-3.5 w-3.5" /> Retry
          </button>
        </div>
      ) : !runs || runs.length === 0 ? (
        <p className="p-6 text-center text-sm text-muted">
          No prompts kept for this task yet. Every session the portal starts on Cruise's servers keeps the exact prompt it was given —
          sessions from before this was added kept none; external agents' runs, chats and document summaries are not kept.
        </p>
      ) : (
        <ul className="divide-y divide-border-soft">
          {runs.map((run) => {
            const engine = engineText(run);
            const runner = runnerText(run);
            const templates = runTemplates(run);
            return (
              <li key={run.executionId} className="flex flex-col gap-1.5 px-4 py-3">
                <div className="flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
                  <span className="text-sm font-semibold text-fg">{runLabel(run)}</span>
                  {run.repo && <span className="font-mono text-xs text-fg-2">{run.repo}</span>}
                  <span className="ml-auto whitespace-nowrap text-[13px] text-muted">{formatWhen(run.startedAt)}</span>
                </div>
                <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-[13px] text-muted">
                  {engine && <span>{engine}</span>}
                  {engine && runner && <span aria-hidden="true">·</span>}
                  {runner && <span>{runner}</span>}
                  {run.settingsVersion !== null && (
                    <span className="rounded-md border border-control-border px-1.5 text-[11px] font-semibold leading-[18px] text-fg-2">v{run.settingsVersion}</span>
                  )}
                  {run.drift.length > 0 && (
                    <Tooltip content={run.drift.map((key) => keyText(key).label).join(", ")}>
                      <span tabIndex={0} className="rounded-full border border-changed-border bg-changed-soft px-2 text-xs font-medium leading-[18px] text-changed">
                        {run.drift.length} {run.drift.length === 1 ? "setting" : "settings"} differed from v{run.settingsVersion}
                      </span>
                    </Tooltip>
                  )}
                </div>
                {templates.length > 0 && (
                  <div className="flex flex-wrap gap-1">
                    {templates.map((template) => (
                      <Chip key={template}>{template}</Chip>
                    ))}
                  </div>
                )}
                {run.promptKept ? (
                  <button type="button" onClick={() => setOpen(run)} className={cn("self-start text-[13px] font-medium text-link hover:underline", phone ? "min-h-11" : "min-h-8")}>
                    View prompt
                  </button>
                ) : (
                  <p className="text-xs text-faint">
                    Prompt not kept ({run.runner === "EXTERNAL" ? "external agent" : "from before prompts were kept"})
                  </p>
                )}
              </li>
            );
          })}
        </ul>
      )}

      {open && (
        <PromptTextModal
          title={`${runLabel(open)}${open.repo ? ` — ${open.repo}` : ""}`}
          subtitle={[`Started ${formatWhen(open.startedAt)}`, engineText(open), runTemplates(open).join(", ") || null].filter(Boolean).join(" · ")}
          text={detail.data?.prompt}
          error={detail.error ? apiErrorMessage(detail.error, "Could not load this prompt.") : undefined}
          loadingText="Loading the prompt…"
          onClose={() => setOpen(null)}
        />
      )}
    </section>
  );
}
