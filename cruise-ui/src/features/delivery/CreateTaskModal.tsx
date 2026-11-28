import { useState, type FormEvent } from "react";
import { X } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { cn } from "@/shared/ui/utils";
import type { DeliveryTask } from "./api";
import { useAvailableRepos, useCreateCruiseTask } from "./hooks";
import { useQaAvailable } from "@/features/organization/hooks";

/** The types a task made in Cruise can have: each picks its phases, as a Jira issue's type does. */
const TYPES = ["Task", "Story", "Bug"] as const;

type Mode = "cruise" | "jira";

/**
 * Add Delivery Task: a New task made in Cruise — a title, its text, its type and repositories — or, while the
 * project has a Jira project, a task From Jira by its issue key. It opens on the form of where the project's new tasks go
 * (Project settings → Tasks): From Jira for a project that keeps them in Jira, New task otherwise.
 */
export function CreateTaskModal({
  onClose,
  onCreateFromJira,
  onCreated,
  isPending,
  jiraProjectKey,
  newTasksInJira = false,
}: {
  onClose: () => void;
  onCreateFromJira: (issueKey: string) => void;
  /** The task made in Cruise, as the server answered it — the page opens it. */
  onCreated: (task: DeliveryTask) => void;
  isPending: boolean;
  /** The project's Jira project; null when it has none, and From Jira is not offered. */
  jiraProjectKey?: string | null;
  /** Whether the project's new tasks start as Jira issues: the modal opens on From Jira. */
  newTasksInJira?: boolean;
}) {
  const jira = Boolean(jiraProjectKey);
  const [mode, setMode] = useState<Mode>(jira && newTasksInJira ? "jira" : "cruise");

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center">
      <div className="absolute inset-0 bg-black/40 dark:bg-black/70" onClick={onClose} />
      <div role="dialog" aria-modal="true" aria-labelledby="create-task-title" className="relative mx-4 w-full max-w-lg rounded-xl bg-surface p-6 shadow-xl">
        <div className="mb-4 flex items-center justify-between">
          <h3 id="create-task-title" className="text-lg font-semibold text-gray-900">
            Add Delivery Task
          </h3>
          <button onClick={onClose} aria-label="Close" className="rounded p-1 text-gray-400 hover:text-gray-600">
            <X className="h-5 w-5" />
          </button>
        </div>
        {jira && (
          <div role="tablist" className="mb-4 flex gap-1 rounded-lg bg-gray-100 p-1">
            <ModeTab active={mode === "cruise"} onClick={() => setMode("cruise")} label="New task" />
            <ModeTab active={mode === "jira"} onClick={() => setMode("jira")} label="From Jira" />
          </div>
        )}
        {mode === "cruise" ? (
          <CruiseTaskForm onClose={onClose} onCreated={onCreated} />
        ) : (
          <JiraTaskForm onClose={onClose} onCreate={onCreateFromJira} isPending={isPending} jiraProjectKey={jiraProjectKey} />
        )}
      </div>
    </div>
  );
}

function ModeTab({ active, onClick, label }: { active: boolean; onClick: () => void; label: string }) {
  return (
    <button
      type="button"
      role="tab"
      aria-selected={active}
      onClick={onClick}
      className={cn("flex-1 rounded-md px-3 py-1.5 text-sm font-medium", active ? "bg-surface text-gray-900 shadow-sm" : "text-gray-600 hover:text-gray-900")}
    >
      {label}
    </button>
  );
}

function CruiseTaskForm({ onClose, onCreated }: { onClose: () => void; onCreated: (task: DeliveryTask) => void }) {
  const { data: available, isLoading } = useAvailableRepos();
  const create = useCreateCruiseTask();
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [issueType, setIssueType] = useState<string>("Task");
  const [chosen, setChosen] = useState<string[] | null>(null);
  const [devTested, setDevTested] = useState(false);
  // Without QA every task closes after Review: there is nothing to choose.
  const qa = useQaAvailable();
  const [start, setStart] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // One repository is the task's, always. With several, none is picked for the person, and none at all is fine: an author who
  // does not know yet leaves them, and the card asks for them before the first phase starts.
  const repos = available ?? [];
  const single = repos.length === 1;
  const selected = single ? repos : (chosen ?? []);
  const toggle = (repo: string) => setChosen(selected.includes(repo) ? selected.filter((r) => r !== repo) : [...selected, repo]);
  // A task with no repositories cannot start: Start now waits for them.
  const canStart = selected.length > 0;
  const startNow = start && canStart;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    try {
      const task = await create.mutateAsync({
        title: title.trim(),
        description: description.trim() || undefined,
        issueType,
        repos: selected,
        devTested,
        start: startNow,
      });
      onCreated(task);
    } catch (err) {
      setError(apiErrorMessage(err, "Could not make the task."));
    }
  };

  return (
    <form onSubmit={submit} className="space-y-4">
      {error && <p className="rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-700">{error}</p>}
      <div>
        <label htmlFor="new-task-title" className="mb-1 block text-sm font-medium text-gray-700">
          Title
        </label>
        <input id="new-task-title" value={title} onChange={(e) => setTitle(e.target.value)} required maxLength={500} placeholder="What should be built or fixed" className="input" />
      </div>
      <div>
        <label htmlFor="new-task-description" className="mb-1 block text-sm font-medium text-gray-700">
          Description
        </label>
        <textarea
          id="new-task-description"
          value={description}
          onChange={(e) => setDescription(e.target.value)}
          rows={6}
          maxLength={50_000}
          placeholder="Context, acceptance criteria, links — everything the agents should know. Markdown works."
          className="input resize-y"
        />
      </div>
      <div className="grid grid-cols-2 gap-3">
        <div>
          <label htmlFor="new-task-type" className="mb-1 block text-sm font-medium text-gray-700">
            Type
          </label>
          <select id="new-task-type" value={issueType} onChange={(e) => setIssueType(e.target.value)} className="input">
            {TYPES.map((t) => (
              <option key={t} value={t}>
                {t}
              </option>
            ))}
          </select>
        </div>
        <div className="flex flex-col justify-end gap-1.5 pb-1">
          {qa && (
            <label className="flex items-center gap-2 text-sm text-gray-700">
              <input type="checkbox" checked={devTested} onChange={(e) => setDevTested(e.target.checked)} />
              Tested by the developer
            </label>
          )}
          <label className={cn("flex items-center gap-2 text-sm", canStart ? "text-gray-700" : "text-gray-400")} title={canStart ? undefined : "Pick a repository to start it now"}>
            <input type="checkbox" checked={startNow} disabled={!canStart} onChange={(e) => setStart(e.target.checked)} />
            Start now
          </label>
        </div>
      </div>
      <fieldset>
        <legend className="mb-1 block text-sm font-medium text-gray-700">
          Repositories{repos.length > 1 && <span className="font-normal text-gray-400"> · optional</span>}
        </legend>
        {isLoading ? (
          <p className="text-sm text-gray-500">Loading…</p>
        ) : repos.length === 0 ? (
          <p className="text-sm text-amber-700">The project has no repositories yet — add them in Project settings → Repositories.</p>
        ) : (
          <div className="flex flex-wrap gap-2">
            {repos.map((repo) => (
              <label
                key={repo}
                className={cn(
                  "flex items-center gap-1.5 rounded-lg border px-2.5 py-1 font-mono text-xs",
                  single ? "cursor-default" : "cursor-pointer",
                  selected.includes(repo) ? "border-blue-300 bg-blue-50 text-blue-700" : "border-gray-200 text-gray-600",
                )}
              >
                <input type="checkbox" className="sr-only" checked={selected.includes(repo)} disabled={single} onChange={() => toggle(repo)} />
                {repo}
              </label>
            ))}
          </div>
        )}
        {repos.length > 1 && selected.length === 0 && (
          <p className="mt-2 text-xs text-gray-500">Not sure yet? Leave them: the task waits for its repositories, and its card asks for them before the first phase starts.</p>
        )}
        {qa && devTested && <p className="mt-2 text-xs text-gray-500">No QA phases: the task closes after Review.</p>}
      </fieldset>
      <p className="text-xs text-gray-500">The task gets its own key in Cruise and reports to no tracker: its phases are its status.</p>
      <div className="flex justify-end gap-2">
        <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
          Cancel
        </button>
        <button
          type="submit"
          disabled={create.isPending || !title.trim()}
          className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {create.isPending ? "Creating…" : startNow ? "Create and start" : "Create"}
        </button>
      </div>
    </form>
  );
}

function JiraTaskForm({
  onClose,
  onCreate,
  isPending,
  jiraProjectKey,
}: {
  onClose: () => void;
  onCreate: (issueKey: string) => void;
  isPending: boolean;
  jiraProjectKey?: string | null;
}) {
  const [issueKey, setIssueKey] = useState("");
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        onCreate(issueKey);
      }}
      className="space-y-4"
    >
      <div>
        <label htmlFor="jira-issue-key" className="mb-1 block text-sm font-medium text-gray-700">
          Jira Issue Key
        </label>
        <input id="jira-issue-key" type="text" value={issueKey} onChange={(e) => setIssueKey(e.target.value)} required placeholder={`${jiraProjectKey ?? "PROJ"}-123`} className="input" />
      </div>
      <div className="flex justify-end gap-2">
        <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
          Cancel
        </button>
        <button type="submit" disabled={isPending || !issueKey} className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50">
          {isPending ? "Creating..." : "Create"}
        </button>
      </div>
    </form>
  );
}
