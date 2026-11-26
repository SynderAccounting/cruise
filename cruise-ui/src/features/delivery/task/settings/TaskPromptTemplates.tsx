import { useRef, useState } from "react";
import { AlertTriangle, RefreshCw } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { useToast } from "@/shared/hooks/useToast";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { cn } from "@/shared/ui/utils";
import { promptProblems } from "@/features/prompts/api";
import { CopyButton, PromptTextModal } from "@/features/prompts/PromptTextModal";
import { lf, normalizePrompt, promptKeyTitle, PROMPT_MAX_CHARS, templateRefText } from "@/features/prompts/text";
import type { TaskPromptTemplate, TaskPromptUse, TaskSettings } from "./api";
import { useEditTaskPromptTemplate, useTaskPromptTemplates } from "./hooks";

const smallButton = (phone: boolean) =>
  cn("inline-flex items-center justify-center gap-1.5 rounded-lg border border-border bg-surface px-3 text-[13px] font-medium text-fg-2 hover:bg-surface-2 disabled:opacity-50", phone ? "min-h-11" : "py-1");

/** "Project name v5", "Organization v2", "Built-in", "This task v2": where the text comes from. */
function refText(ref: TaskPromptUse, projectName: string): string {
  if (ref.source === "TASK") return ref.version == null ? "This task" : `This task v${ref.version}`;
  if (ref.source === "PROJECT") return ref.version == null ? projectName : `${projectName} v${ref.version}`;
  return templateRefText(ref);
}

/** The editor of one prompt for this task alone: the kept text, the project's text to read or copy, and the server's reasons. */
function EditPromptDialog({
  taskId,
  item,
  baseVersion,
  liveVersion,
  projectName,
  onClose,
}: {
  taskId: string;
  item: TaskPromptTemplate;
  baseVersion: number;
  liveVersion: number;
  projectName: string;
  onClose: () => void;
}) {
  const addToast = useToast((s) => s.add);
  const { save } = useEditTaskPromptTemplate(taskId);
  const [text, setText] = useState(lf(item.body));
  const [showProject, setShowProject] = useState(false);
  const projectRef = useRef<HTMLPreElement>(null);
  const problems = save.error ? promptProblems(save.error) : null;
  const unchanged = normalizePrompt(text) === normalizePrompt(item.body);
  const tooLong = text.length > PROMPT_MAX_CHARS;
  // The text was opened at baseVersion: saved over a later version, it would replace whatever changed meanwhile unseen.
  const stale = liveVersion !== baseVersion;
  const submit = () =>
    save.mutate(
      { key: item.key, body: text, baseVersion },
      {
        onSuccess: (data) => {
          const now = data.snapshot?.version ?? null;
          addToast(
            now !== null && now === baseVersion
              ? { title: "No change", message: "The task already keeps this text.", type: "info" }
              : { title: "Prompt saved", message: `Saved as v${now}.`, type: "success" },
          );
          onClose();
        },
      },
    );
  return (
    <ResponsiveDialog
      title={`${promptKeyTitle(item.key)} prompt for this task`}
      description={`Only this task uses this text, from its next session. ${projectName}'s own prompt stays as it is.`}
      onClose={onClose}
      width={720}
      footer={
        <DialogActions>
          <button type="button" onClick={onClose} className="rounded-lg bg-surface-2 px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
            Cancel
          </button>
          <button
            type="button"
            disabled={save.isPending || stale || unchanged || tooLong || normalizePrompt(text) === ""}
            onClick={submit}
            className="rounded-lg bg-accent px-4 py-2 text-sm font-medium text-white hover:opacity-90 disabled:opacity-50"
          >
            {save.isPending ? "Saving…" : "Save for this task"}
          </button>
        </DialogActions>
      }
    >
      <label htmlFor="task-prompt-text" className="sr-only">
        Prompt text
      </label>
      <textarea
        id="task-prompt-text"
        value={text}
        onChange={(event) => {
          setText(event.target.value);
          if (save.error) save.reset();
        }}
        spellCheck={false}
        rows={16}
        aria-invalid={problems ? true : undefined}
        className={cn(
          "block min-h-[200px] w-full resize-y rounded-lg border bg-surface px-3 py-2 font-mono text-[12.5px] leading-5 text-fg focus:outline-none focus:ring-2 focus:ring-blue-500",
          problems ? "border-red-300" : "border-control-border",
        )}
      />
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-muted">
        <span>
          {text.length.toLocaleString()} / {PROMPT_MAX_CHARS.toLocaleString()} characters
        </span>
        {tooLong && <span className="text-changed">Too long: the server takes at most {PROMPT_MAX_CHARS.toLocaleString()} characters.</span>}
        <button type="button" onClick={() => setShowProject((v) => !v)} aria-expanded={showProject} className={cn("font-medium text-link hover:underline", "min-h-8")}>
          {showProject ? `Hide ${projectName}'s text` : `Show ${projectName}'s text`}
        </button>
      </div>
      {showProject && (
        <div className="flex flex-col gap-2 rounded-lg border border-border-soft bg-sunken p-3">
          <div className="flex items-center justify-between gap-2 text-xs text-muted">
            <span>{projectName}'s text now ({refText(item.backend, projectName)})</span>
            <CopyButton text={item.backendBody} target={projectRef} />
          </div>
          <pre ref={projectRef} className="max-h-60 overflow-y-auto whitespace-pre-wrap break-words font-mono text-[12.5px] leading-5 text-fg-2">
            {item.backendBody}
          </pre>
        </div>
      )}
      {problems && (
        <div role="alert" className="rounded-md border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-800">
          <p className="font-medium">Not saved:</p>
          <ul className="mt-1 list-disc space-y-0.5 pl-5">
            {problems.map((problem) => (
              <li key={problem}>{problem}</li>
            ))}
          </ul>
        </div>
      )}
      {stale && (
        <p role="alert" className="text-sm text-changed">
          The task's settings changed since you opened this (now v{liveVersion}). Copy your text, close this window and open it again.
        </p>
      )}
      {save.error && !problems && <p role="alert" className="whitespace-pre-line text-sm text-changed">{apiErrorMessage(save.error, "Could not save the prompt.")}</p>}
    </ResponsiveDialog>
  );
}

/** "Reset to {Project}'s", asked first: the task goes back to the project's template as a new version. */
function ResetPromptDialog({ taskId, item, baseVersion, projectName, onClose }: { taskId: string; item: TaskPromptTemplate; baseVersion: number; projectName: string; onClose: () => void }) {
  const addToast = useToast((s) => s.add);
  const { reset } = useEditTaskPromptTemplate(taskId);
  const confirm = () =>
    reset.mutate(
      { key: item.key, baseVersion },
      {
        onSuccess: (data) => {
          addToast({ title: "Prompt reset", message: `Saved as v${data.snapshot?.version ?? "?"}.`, type: "success" });
          onClose();
        },
      },
    );
  return (
    <ResponsiveDialog
      title={`Reset the ${promptKeyTitle(item.key)} prompt?`}
      description={`This task's own text is dropped and the next session uses ${projectName}'s current ${promptKeyTitle(item.key)} prompt.`}
      onClose={onClose}
      alert
    >
      {reset.error && <p className="whitespace-pre-line text-sm text-changed">{apiErrorMessage(reset.error, `Could not reset to ${projectName}'s.`)}</p>}
      <DialogActions>
        <button type="button" onClick={onClose} className="rounded-lg bg-surface-2 px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
          Cancel
        </button>
        <button type="button" disabled={reset.isPending} onClick={confirm} className="rounded-lg bg-accent px-4 py-2 text-sm font-medium text-white hover:opacity-90 disabled:opacity-50">
          {reset.isPending ? "Saving…" : `Reset to ${projectName}'s`}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );
}

/**
 * The Prompts section's "Prompt templates" block: each prompt the task keeps and where its text comes from. A prompt editor
 * gets Edit for this task and, for the task's own texts, Reset to the project's; the task's owner — whose GitHub token the
 * session runs the text under — reads each one.
 */
export function TaskPromptTemplates({ taskId, settings, projectName }: { taskId: string; settings: TaskSettings; projectName: string }) {
  const phone = useShellMode() === "phone";
  const mayEdit = settings.canEditPrompts;
  const { data, error, isLoading, refetch } = useTaskPromptTemplates(taskId, mayEdit || settings.canReadPrompts === true);
  const [reading, setReading] = useState<TaskPromptTemplate | null>(null);
  // Each dialog keeps the version it was opened at: the settings are read again every minute meanwhile.
  const [editing, setEditing] = useState<{ item: TaskPromptTemplate; base: number } | null>(null);
  const [resetting, setResetting] = useState<{ item: TaskPromptTemplate; base: number } | null>(null);
  const version = settings.snapshot?.version ?? null;
  return (
    <div className="border-b border-border-soft">
      <div className="px-4 pt-3">
        <h4 className="text-[13px] font-semibold text-fg">Prompt templates</h4>
        <p className="text-[13px] text-fg-2">
          {mayEdit
            ? `What the next session of this task starts from. Edit one for this task alone; ${projectName}'s own prompt stays as it is.`
            : "What the next session of this task starts from, under your GitHub token. A change is written in the task's log."}
        </p>
      </div>
      {version === null ? (
        <p className="px-4 py-3 text-sm text-muted">The task has not started yet: it takes {projectName}'s prompts when it does.</p>
      ) : isLoading ? (
        <p className="flex items-center gap-2 px-4 py-3 text-sm text-muted">
          <RefreshCw className="h-4 w-4 animate-spin" /> Loading the templates…
        </p>
      ) : error && !data ? (
        <div className="px-4 py-3 text-sm">
          <p className="flex items-center gap-2 whitespace-pre-line text-changed">
            <AlertTriangle className="h-4 w-4 shrink-0" />
            {apiErrorMessage(error, "Could not load the prompt templates")}
          </p>
          <button type="button" onClick={() => void refetch()} className={cn(smallButton(phone), "mt-2")}>
            <RefreshCw className="h-3.5 w-3.5" /> Retry
          </button>
        </div>
      ) : (
        <ul className="mt-1 divide-y divide-border-soft">
          {(data ?? []).map((item) => (
            <li key={item.key} className={cn("px-4 py-2.5", phone ? "flex flex-col gap-2" : "flex items-center justify-between gap-4")}>
              <div className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
                <span className="text-sm font-medium text-fg">{promptKeyTitle(item.key)}</span>
                <span className="text-[13px] text-fg-2">{refText(item.next, projectName)}</span>
                {item.setForTask && <span className="whitespace-nowrap rounded-full border border-changed-border bg-changed-soft px-2 text-xs font-medium leading-[18px] text-changed">set for this task</span>}
              </div>
              <div className="flex shrink-0 flex-wrap gap-2">
                {!mayEdit && (
                  <button type="button" onClick={() => setReading(item)} className={smallButton(phone)}>
                    Read
                  </button>
                )}
                {mayEdit && (
                  <button type="button" onClick={() => version !== null && setEditing({ item, base: version })} className={smallButton(phone)}>
                    Edit for this task
                  </button>
                )}
                {mayEdit && item.setForTask && (
                  <button type="button" onClick={() => version !== null && setResetting({ item, base: version })} className={smallButton(phone)}>
                    Reset to {projectName}'s
                  </button>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}
      {editing && version !== null && (
        <EditPromptDialog taskId={taskId} item={editing.item} baseVersion={editing.base} liveVersion={version} projectName={projectName} onClose={() => setEditing(null)} />
      )}
      {reading && (
        <PromptTextModal title={`${promptKeyTitle(reading.key)} — what the next session starts from`} subtitle={refText(reading.next, projectName)} text={reading.body} onClose={() => setReading(null)} />
      )}
      {resetting && version !== null && (
        <ResetPromptDialog taskId={taskId} item={resetting.item} baseVersion={resetting.base} projectName={projectName} onClose={() => setResetting(null)} />
      )}
    </div>
  );
}
