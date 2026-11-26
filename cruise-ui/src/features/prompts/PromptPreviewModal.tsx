import { useEffect, useId, useRef, useState } from "react";
import { AlertTriangle, Loader2, RefreshCw, Search } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { phaseLabel } from "@/features/delivery/phaseLabels";
import { useTaskSettings } from "@/features/delivery/task/settings/hooks";
import type { PromptKey } from "./api";
import { usePreviewTasks, usePromptPreview } from "./hooks";
import { PromptTextModal } from "./PromptTextModal";
import { promptKeyTitle, templateRefText, type PreviewTask } from "./text";

/**
 * Preview: the full prompt [promptKey] would give a task of this project if its phase started now — the key's phase, or
 * for Project rules the task's current or next code phase — with [draft], the card's unsaved text, when there is one.
 * The task is picked here first, and kept for the page's next preview ([task], [onTask]).
 */
export function PromptPreviewModal({
  promptKey,
  title,
  draft,
  task,
  onTask,
  onClose,
}: {
  promptKey: PromptKey;
  title: string;
  draft: string | undefined;
  task: PreviewTask | null;
  onTask: (task: PreviewTask) => void;
  onClose: () => void;
}) {
  const [picking, setPicking] = useState(task === null);
  const shown = picking ? null : task;
  const preview = usePromptPreview(promptKey, shown?.id ?? null, draft);
  const problems = preview.data?.problems ?? [];
  // The task keeps its own version of a template: when that is not the one a task starting now gets, one quiet line says so.
  const kept = useTaskSettings(shown?.id ?? "", shown !== null).data;
  const keptEntry = kept?.snapshot ? kept.prompts.find((p) => p.key === promptKey && p.kept) : undefined;
  const keptNote =
    kept?.snapshot && keptEntry && (keptEntry.next.source !== keptEntry.backend.source || keptEntry.next.version !== keptEntry.backend.version || keptEntry.next.hash !== keptEntry.backend.hash)
      ? `${promptKeyTitle(promptKey)}: this task keeps ${templateRefText(keptEntry.next)} from its settings v${kept.snapshot.version}.`
      : null;

  const before = picking ? (
    <TaskPicker
      onPick={(picked) => {
        onTask(picked);
        setPicking(false);
      }}
      onCancel={task ? () => setPicking(false) : undefined}
    />
  ) : (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center gap-2 text-sm">
        <span className="text-gray-600">For</span>
        <span className="font-mono font-medium text-gray-900">{task?.issueKey}</span>
        {task?.summary && <span className="min-w-0 truncate text-gray-700">{task.summary}</span>}
        <button type="button" onClick={() => setPicking(true)} className="text-[13px] font-medium text-blue-700 hover:text-blue-900">
          Change task
        </button>
      </div>
      {keptNote && <p className="text-[13px] text-muted">{keptNote}</p>}
      {problems.length > 0 && (
        <div className="rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-[13px] text-amber-900">
          <p className="flex items-center gap-1.5 font-medium">
            <AlertTriangle className="h-3.5 w-3.5" aria-hidden="true" /> The server found problems with this text:
          </p>
          <ul className="mt-1 list-disc space-y-0.5 pl-5">
            {problems.map((problem) => (
              <li key={problem}>{problem}</li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );

  return (
    <PromptTextModal
      title={`Preview — ${title}`}
      subtitle={
        draft !== undefined
          ? "With your unsaved changes, as the phase would start now."
          : "With the text that applies now, as the phase would start now."
      }
      before={before}
      text={shown ? preview.data?.prompt : undefined}
      idle={picking ? "Pick a task of this project to see the prompt it would get." : undefined}
      loadingText="Rendering the prompt…"
      error={
        preview.error ? (
          <>
            {apiErrorMessage(preview.error, "Could not render the prompt.")}{" "}
            <button type="button" onClick={() => void preview.refetch()} className="ml-1 inline-flex items-center gap-1 font-medium underline">
              <RefreshCw className="h-3.5 w-3.5" /> Try again
            </button>
          </>
        ) : undefined
      }
      onClose={onClose}
    />
  );
}

/** A search over the project's tasks, by key or summary; a click picks one. */
function TaskPicker({ onPick, onCancel }: { onPick: (task: PreviewTask) => void; onCancel?: () => void }) {
  const inputId = useId();
  const [search, setSearch] = useState("");
  const [debounced, setDebounced] = useState("");
  const inputRef = useRef<HTMLInputElement>(null);
  useEffect(() => inputRef.current?.focus(), []);
  // One request per pause in typing, not per keystroke.
  useEffect(() => {
    const timer = setTimeout(() => setDebounced(search.trim()), 250);
    return () => clearTimeout(timer);
  }, [search]);
  const { data, isFetching, error } = usePreviewTasks(debounced);
  const tasks = data?.items ?? [];

  return (
    <div className="space-y-2">
      <div className="flex items-center gap-2">
        <label htmlFor={inputId} className="sr-only">
          Find a task
        </label>
        <div className="relative flex-1">
          <Search className="pointer-events-none absolute left-2.5 top-1/2 h-4 w-4 -translate-y-1/2 text-gray-400" aria-hidden="true" />
          <input
            ref={inputRef}
            id={inputId}
            type="search"
            value={search}
            onChange={(event) => setSearch(event.target.value)}
            onKeyDown={(event) => {
              // Escape in the search clears it; it never closes the preview.
              if (event.key !== "Escape") return;
              event.preventDefault();
              event.stopPropagation();
              setSearch("");
            }}
            placeholder="Find a task by key or summary"
            className="input h-9 pl-8"
          />
        </div>
        {isFetching && <Loader2 className="h-4 w-4 animate-spin text-gray-400" aria-label="Searching" />}
        {onCancel && (
          <button type="button" onClick={onCancel} className="text-[13px] font-medium text-gray-600 hover:text-gray-800">
            Cancel
          </button>
        )}
      </div>
      {error ? (
        <p className="whitespace-pre-line text-[13px] text-red-700">{apiErrorMessage(error, "Could not read the tasks.")}</p>
      ) : data && tasks.length === 0 ? (
        <p className="text-[13px] text-gray-500">{debounced ? `No task matches “${debounced}”.` : "This project has no tasks yet."}</p>
      ) : (
        <ul aria-label="Tasks" className="max-h-56 divide-y divide-gray-100 overflow-y-auto rounded-lg border border-gray-200 bg-surface">
          {tasks.map((task) => (
            <li key={task.id}>
              <button
                type="button"
                onClick={() => onPick({ id: task.id, issueKey: task.issueKey, summary: task.summary, phase: task.phase })}
                className="flex w-full items-center gap-3 px-3 py-2 text-left text-sm hover:bg-blue-50 focus:bg-blue-50 focus:outline-none"
              >
                <span className="w-24 shrink-0 font-mono text-[13px] font-medium text-gray-900">{task.issueKey}</span>
                <span className="min-w-0 flex-1 truncate text-gray-700">{task.summary ?? ""}</span>
                <span className="shrink-0 rounded-full bg-gray-100 px-2 py-0.5 text-xs text-gray-600">{phaseLabel(task.phase)}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
