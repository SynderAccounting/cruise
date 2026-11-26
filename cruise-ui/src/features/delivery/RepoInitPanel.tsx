import { Suspense, useCallback, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Download, Eye, GitBranch, Info, Loader2, RefreshCw } from "lucide-react";
import { useReposStatus, useInitRepos, useGenerateAgentsFile, useRepoAgentsFile, useRefreshRepos } from "./hooks";
import type { AgentsFileInfo, RepoInitProgressEvent, RepoInitStepStatus, RepoRefreshInfo, RepoState, RepoStatus } from "./api";
import { downloadFile } from "@/shared/api/download";
import { useWebSocketSubscribe } from "@/shared/hooks/useWebSocket";
import { useAuth } from "@/shared/hooks/useAuth";
import { useLocalSessions } from "@/features/organization/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Tooltip } from "@/shared/ui/Tooltip";
import { cn } from "@/shared/ui/utils";
import { lazyPage } from "@/app/lazyPage";

const DocPreviewModal = lazyPage(() => import("./DocPreviewModal").then((m) => m.DocPreviewModal));

/** A clone on this server, as the page names it: one not made yet is waiting for Initialize repositories, not lost. */
const stateLabels: Record<RepoState, string> = {
  PRESENT: "Present",
  MISSING: "Not cloned yet",
  NOT_A_GIT_REPO: "Not a git repository",
};

/** What the page says of a repository of an organization whose sessions do not run here: Cruise holds no clone of it. */
const CLONED_BY_AGENTS = "Cloned by your agents";

const stepLabels: Record<RepoInitStepStatus, string> = {
  QUEUED: "Queued",
  CLONING: "Cloning…",
  DONE: "Done",
  FAILED: "Failed",
  SKIPPED: "Skipped",
};

/** How a step of a running initialization reads: work going on or done in green, a repository left out in amber, a failure in red. */
const stepTone: Record<RepoInitStepStatus, string> = {
  QUEUED: "text-gray-500",
  CLONING: "text-green-700",
  DONE: "text-green-700",
  FAILED: "text-red-700",
  SKIPPED: "text-amber-700",
};

type Step = { status: RepoInitStepStatus; message?: string };

export function RepoInitPanel() {
  const qc = useQueryClient();
  const { data: status } = useReposStatus();
  const initMutation = useInitRepos();
  const refreshMutation = useRefreshRepos();
  const generateAgentsFile = useGenerateAgentsFile();
  const { available: localSessions, reason: localSessionsReason } = useLocalSessions();
  const [live, setLive] = useState<Record<string, Step>>({});
  const [previewRepo, setPreviewRepo] = useState<string | null>(null);

  const onEvent = useCallback(
    (body: unknown) => {
      const ev = (typeof body === "string" ? JSON.parse(body) : body) as RepoInitProgressEvent;
      if (ev.type === "finished") {
        qc.invalidateQueries({ queryKey: ["delivery", "repos-status"] });
        return;
      }
      if (ev.repo && ev.status) {
        setLive((prev) => ({ ...prev, [ev.repo!]: { status: ev.status!, message: ev.message } }));
      }
    },
    [qc],
  );

  const projectId = useAuth((s) => s.currentProjectId);
  useWebSocketSubscribe(projectId ? `/topic/project/${projectId}/delivery/repo-init` : null, onEvent);

  const inProgress = status?.inProgress ?? false;
  const refreshInProgress = status?.refreshInProgress ?? false;
  const repos = status?.repos ?? [];
  // Why the last Initialize or Refresh did not start, kept on the page until the next press: a toast alone is gone in seconds.
  const refused = initMutation.isError
    ? apiErrorMessage(initMutation.error, "The repositories were not initialized.")
    : refreshMutation.isError
      ? apiErrorMessage(refreshMutation.error, "The repositories were not refreshed.")
      : null;
  // The same for the agents' guide, on the row of the repository it was pressed for.
  const guideRefused = generateAgentsFile.isError
    ? { repo: generateAgentsFile.variables, why: apiErrorMessage(generateAgentsFile.error, "AGENTS.md was not generated.") }
    : null;

  return (
    <div className="rounded-lg border border-gray-200 p-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2 font-medium text-gray-800">
          <GitBranch className="h-4 w-4" /> Repositories
          {localSessions && status?.basePath && <span className="text-xs text-gray-400">({status.basePath})</span>}
        </div>
        {localSessions ? (
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => {
                initMutation.reset();
                refreshMutation.mutate();
              }}
              disabled={inProgress || refreshInProgress || refreshMutation.isPending || !localSessions}
              title={localSessions ? undefined : localSessionsReason ?? undefined}
              className={cn(
                "inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium",
                inProgress || refreshInProgress || refreshMutation.isPending || !localSessions
                  ? "cursor-not-allowed bg-gray-100 text-gray-400"
                  : "border border-gray-200 text-gray-700 hover:bg-gray-50",
              )}
            >
              <RefreshCw className={cn("h-4 w-4", refreshInProgress && "animate-spin")} />
              {refreshInProgress ? "Refreshing…" : "Refresh"}
            </button>
            <button
              type="button"
              onClick={() => {
                setLive({});
                refreshMutation.reset();
                initMutation.mutate();
              }}
              disabled={inProgress || initMutation.isPending || !localSessions}
              title={localSessions ? undefined : localSessionsReason ?? undefined}
              className={cn(
                "inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium",
                inProgress || initMutation.isPending || !localSessions
                  ? "cursor-not-allowed bg-gray-100 text-gray-400"
                  : "bg-blue-600 text-white hover:bg-blue-700 dark:hover:bg-blue-500",
              )}
            >
              <RefreshCw className={cn("h-4 w-4", inProgress && "animate-spin")} />
              {inProgress ? "Initializing…" : "Initialize repositories"}
            </button>
          </div>
        ) : (
          // An organization without local sessions keeps no copy of its code on Cruise: its agents clone it themselves.
          <p className="text-xs text-gray-500">Cruise keeps no copy of your code — your agents clone these repositories themselves.</p>
        )}
      </div>

      {refused && (
        <p role="alert" className="mt-2 whitespace-pre-line text-sm text-red-700">
          {refused}
        </p>
      )}

      <div className="mt-3 relative overflow-x-auto">
        <table className="mt-3 w-full text-sm">
          <thead>
            <tr className="border-b border-gray-100 text-left text-xs font-medium text-gray-400">
              <th className="py-1.5 font-medium">Repository</th>
              <th className="py-1.5 font-medium">Status</th>
              {localSessions && <th className="whitespace-nowrap py-1.5 pl-3 text-right font-medium">Agent guide</th>}
              {localSessions && <th className="whitespace-nowrap py-1.5 pl-3 text-right font-medium">Last refreshed</th>}
            </tr>
          </thead>
          <tbody className="divide-y divide-gray-100">
            {repos.map((r) => {
              const step = live[r.repo];
              // No clone of it is kept here, so there is no path on this server to show and nothing to be missing.
              if (!localSessions) {
                return (
                  <tr key={r.repo}>
                    <td className="py-1.5 font-mono text-gray-700">{r.repo}</td>
                    <td className="py-1.5 text-gray-500">{CLONED_BY_AGENTS}</td>
                  </tr>
                );
              }
              return (
                <tr key={r.repo}>
                  <td className="py-1.5 font-mono text-gray-700">
                    {r.repo}
                    <div className="font-sans text-xs font-normal text-gray-400">{r.localPath}</div>
                  </td>
                  <td className="py-1.5 text-gray-500">{step ? <StepNote step={step} /> : stateLabels[r.state]}</td>
                  <td className="py-1.5 text-right">
                    <AgentsFileCell
                      row={r}
                      isPreviewing={previewRepo === r.repo}
                      refused={guideRefused?.repo === r.repo ? guideRefused.why : null}
                      onPreview={() => setPreviewRepo(r.repo)}
                      onGenerate={() => generateAgentsFile.mutate(r.repo)}
                    />
                  </td>
                  <td className="py-1.5 text-right">
                    <RefreshCell refresh={r.refresh} state={r.state} />
                  </td>
                </tr>
              );
            })}
            {repos.length === 0 && (
              <tr>
                <td colSpan={localSessions ? 4 : 2} className="py-1.5 text-gray-400">
                  No target repos configured.
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>

      {previewRepo && (
        <Suspense fallback={null}>
          <AgentsFilePreview repo={previewRepo} onClose={() => setPreviewRepo(null)} />
        </Suspense>
      )}
    </div>
  );
}

/**
 * A step of the running initialization. While the step is going, its note is what it is doing now — "Installing npm
 * dependencies…" — and takes the label's place; a repository left out or a failure keeps its label, with the reason after.
 */
function StepNote({ step }: { step: Step }) {
  const note = step.message?.trim();
  const going = step.status === "QUEUED" || step.status === "CLONING";
  if (going && note) return <span className={stepTone[step.status]}>{note.charAt(0).toUpperCase() + note.slice(1)}</span>;
  return (
    <span className={stepTone[step.status]}>
      {stepLabels[step.status]}
      {note && <span className="ml-2 break-words">{note}</span>}
    </span>
  );
}

/** What the guide's (i) says: the file's name, whose it is, and when it last changed. */
function guideAbout(guide: AgentsFileInfo) {
  const name = guide.fileName ?? "AGENTS.md";
  const when = guide.updatedAt ? `${relativeTime(guide.updatedAt)} · ${new Date(guide.updatedAt).toLocaleString()}` : null;
  return (
    <span className="block text-left">
      <span className="block font-mono">{name}</span>
      <span className="block font-normal">
        {guide.source === "committed"
          ? "Committed in the repository: its own file, read by every session and never written by Cruise."
          : name === "AGENTS.md"
            ? "Generated by Cruise: a local file, read by every session and kept out of every branch."
            : "Generated by Cruise before the guide was AGENTS.md. Update renames it and brings it up to date."}
      </span>
      {when && <span className="block font-normal">{guide.source === "committed" ? "Last commit" : "Updated"}: {when}</span>}
    </span>
  );
}

/**
 * A repository's guide for agents — its AGENTS.md: (i) with the file's name and when it changed, whose it is, Preview and
 * Download, and Update for one Cruise generated; Generate where the clone has none. The project's connected engine writes it.
 */
function AgentsFileCell({
  row,
  isPreviewing,
  refused,
  onPreview,
  onGenerate,
}: {
  row: RepoStatus;
  isPreviewing: boolean;
  /** Why the last Generate or Update of this repository did not start; null when it did, or none was pressed. */
  refused: string | null;
  onPreview: () => void;
  onGenerate: () => void;
}) {
  const { available: localSessions, reason: localSessionsReason } = useLocalSessions();
  if (row.state !== "PRESENT" || !row.agentsFile) {
    return <span className="text-gray-300">—</span>;
  }
  const guide = row.agentsFile;
  if (guide.generating) {
    return (
      <span className="inline-flex items-center gap-1 text-green-700">
        <Loader2 className="h-3.5 w-3.5 animate-spin" /> {guide.engine ? `${guide.engine} is writing…` : "Writing…"}
      </span>
    );
  }
  // A refusal is a sentence that says what to set and where: shown whole, never cut. A failed run's reason is the engine's own.
  const problem = refused ? (
    <span role="alert" className="max-w-[24rem] whitespace-pre-line text-right text-xs text-red-700">
      {refused}
    </span>
  ) : (
    guide.error && (
      <span className="max-w-[16rem] truncate text-xs text-red-700" title={guide.error}>
        {guide.error}
      </span>
    )
  );
  if (guide.present) {
    const name = guide.fileName ?? "AGENTS.md";
    return (
      <div className="inline-flex items-center justify-end gap-1">
        {problem}
        <Tooltip content={guideAbout(guide)} side="left">
          <button type="button" aria-label={`About ${name}`} className="rounded p-1.5 text-gray-400 transition-colors hover:bg-gray-100 hover:text-gray-700">
            <Info className="h-4 w-4" aria-hidden="true" />
          </button>
        </Tooltip>
        {guide.source && (
          <span
            className={cn(
              "mr-1 rounded px-1.5 py-0.5 text-[10px] font-medium",
              guide.source === "committed" ? "bg-green-100 text-green-700" : "bg-amber-100 text-amber-700",
            )}
          >
            {guide.source}
          </span>
        )}
        <Tooltip content={`Preview ${name}`} side="top">
          <button
            type="button"
            onClick={onPreview}
            disabled={isPreviewing}
            aria-label={`Preview ${name}`}
            className="rounded p-1.5 text-gray-400 transition-colors hover:bg-blue-50 hover:text-blue-700"
          >
            <Eye className="h-4 w-4" aria-hidden="true" />
          </button>
        </Tooltip>
        <Tooltip content={`Download ${name}`} side="top">
          <button
            type="button"
            onClick={() => void downloadFile(`/api/delivery/repos/${encodeURIComponent(row.repo)}/agents-file/download`, `${row.repo}-${name}`)}
            aria-label={`Download ${name}`}
            className="rounded p-1.5 text-gray-400 transition-colors hover:bg-blue-50 hover:text-blue-700"
          >
            <Download className="h-4 w-4" aria-hidden="true" />
          </button>
        </Tooltip>
        {guide.source === "generated" && (
          <Tooltip
            content={localSessions ? "Update AGENTS.md: the project's engine checks it against the repository as it is now" : (localSessionsReason ?? null)}
            side="top"
          >
            <button
              type="button"
              onClick={onGenerate}
              disabled={!localSessions}
              aria-label="Update AGENTS.md"
              className="rounded p-1.5 text-gray-400 transition-colors hover:bg-blue-50 hover:text-blue-700 disabled:cursor-not-allowed disabled:text-gray-300 disabled:hover:bg-transparent"
            >
              <RefreshCw className="h-4 w-4" aria-hidden="true" />
            </button>
          </Tooltip>
        )}
      </div>
    );
  }
  return (
    <div className="inline-flex items-center justify-end gap-2">
      {problem}
      <Tooltip content={localSessions ? "Generate AGENTS.md with the engine the project has connected" : (localSessionsReason ?? null)} side="top">
        <button
          type="button"
          onClick={onGenerate}
          disabled={!localSessions}
          className="rounded px-2 py-1 text-xs font-medium text-blue-700 transition-colors hover:bg-blue-50 disabled:cursor-not-allowed disabled:text-gray-300 disabled:hover:bg-transparent"
        >
          Generate
        </button>
      </Tooltip>
    </div>
  );
}

function RefreshCell({ refresh, state }: { refresh?: RepoRefreshInfo | null; state: RepoState }) {
  if (state !== "PRESENT" || !refresh || !refresh.lastFetchedAt) {
    return <span className="text-gray-300">—</span>;
  }
  const rel = relativeTime(refresh.lastFetchedAt);
  if (refresh.status === "FAILED") {
    return (
      <span className="inline-flex items-center gap-1 text-red-500" title={refresh.error ?? "fetch failed"}>
        <span className="h-1.5 w-1.5 rounded-full bg-red-500" /> failed · {rel}
      </span>
    );
  }
  return (
    <span className="text-gray-500" title={new Date(refresh.lastFetchedAt).toLocaleString()}>
      {rel}
    </span>
  );
}

function relativeTime(iso: string): string {
  const then = new Date(iso).getTime();
  if (Number.isNaN(then)) return "—";
  const secs = Math.max(0, Math.round((Date.now() - then) / 1000));
  if (secs < 60) return `${secs}s ago`;
  const mins = Math.round(secs / 60);
  if (mins < 60) return `${mins} min ago`;
  const hrs = Math.round(mins / 60);
  if (hrs < 24) return `${hrs}h ago`;
  return `${Math.round(hrs / 24)}d ago`;
}

function AgentsFilePreview({ repo, onClose }: { repo: string; onClose: () => void }) {
  const { data, isLoading, isError } = useRepoAgentsFile(repo);
  if (isLoading) {
    return (
      <div className="fixed inset-0 z-50 flex items-center justify-center bg-surface/80">
        <Loader2 className="h-6 w-6 animate-spin text-gray-400" />
      </div>
    );
  }
  if (isError || !data) {
    return (
      <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 dark:bg-black/70" onClick={onClose}>
        <div className="rounded-lg bg-surface p-6 text-sm text-gray-700 shadow-xl" onClick={(e) => e.stopPropagation()}>
          Could not load the file.
          <button onClick={onClose} className="ml-3 text-blue-700 hover:underline">
            Close
          </button>
        </div>
      </div>
    );
  }
  return (
    <DocPreviewModal repo={repo} fileName={data.fileName} source={data.source} content={data.content} onClose={onClose} />
  );
}
