import { Suspense, useState, type ReactNode } from "react";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { AlertTriangle, Download, ExternalLink, Maximize2, MoreHorizontal, Pencil, RefreshCw, Send, Sparkles } from "lucide-react";
import type { ArchivedLogSummary, BugFix, DeliveryPhase, DeliveryTask, FeedbackInfo, InsightInfo, LogArchiveReason, PhaseDocument } from "../api";
import {
  useArchivedLog,
  useArchivedLogs,
  useBugFixes,
  useFullReworkBugFix,
  useRefreshBugFixes,
  useRequestBugFixChanges,
  useRetryBugFix,
  useReworkBugFix,
  useSendDocToJira,
  useSummarizeDoc,
  useTaskBugs,
} from "../hooks";
import { phaseLabels } from "../phaseLabels";
import { DocEditor } from "../DocEditor";
import { ReportBugForm } from "../ReportBugForm";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { downloadFile } from "@/shared/api/download";
import { useWebSocket } from "@/shared/hooks/useWebSocket";
import { cn } from "@/shared/ui/utils";
import { Tooltip } from "@/shared/ui/Tooltip";
import { Refusal, type RefusedProps } from "@/shared/ui/Refusal";
import { formatDuration, isQaPhase } from "./model";
import { IdleBadge } from "./parts";
import { RequestChangesDialog } from "./dialogs";
import { useTaskLog } from "./taskLog";
import { lazyPage } from "@/app/lazyPage";

// Lazy-loaded so react-markdown + remark-gfm land in a separate chunk fetched only when first needed.
const DocPreviewModal = lazyPage(() => import("../DocPreviewModal").then((m) => m.DocPreviewModal));
const DocSummary = lazyPage(() => import("../DocSummary").then((m) => m.DocSummary));

export const TASK_TABS = ["docs", "log", "sources", "settings", "bugs", "chat", "feedback", "insights"] as const;
export type TaskTab = (typeof TASK_TABS)[number];

/** The tab bar: the task's sections, scrolling sideways on a phone. */
export function TabBar({
  tabs,
  active,
  onSelect,
}: {
  tabs: { key: TaskTab; label: string; badge?: ReactNode }[];
  active: TaskTab;
  onSelect: (tab: TaskTab) => void;
}) {
  return (
    <div role="tablist" aria-label="Task sections" className="flex gap-1 overflow-x-auto border-b border-border [scrollbar-width:none]">
      {tabs.map((tab) => (
        <button
          key={tab.key}
          type="button"
          role="tab"
          aria-selected={active === tab.key}
          onClick={() => onSelect(tab.key)}
          className={cn(
            "-mb-px inline-flex h-11 shrink-0 items-center gap-1.5 whitespace-nowrap border-b-2 px-3.5 text-sm",
            active === tab.key ? "border-blue-600 font-semibold text-link" : "border-transparent font-medium text-muted hover:text-fg",
          )}
        >
          {tab.label}
          {tab.badge}
        </button>
      ))}
    </div>
  );
}

/** Why an archived log went, in the Phase output tab's list. */
const ARCHIVE_REASON: Record<LogArchiveReason, string> = {
  PHASE_MOVED_ON: "moved on",
  PHASE_STARTED: "started again",
  PHASES_CHANGED: "phases changed",
  FULL_REWORK: "full rework",
};

/** "Plan · moved on · 10 Oct, 10:23 · 120K chars": whose log it was, why it went, when, and how much of it there is. */
function archivedLogLabel(a: ArchivedLogSummary): string {
  const when = new Date(a.archivedAt).toLocaleString(undefined, { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
  const size = a.length < 1000 ? `${a.length} chars` : a.length < 1_000_000 ? `${Math.round(a.length / 1000)}K chars` : `${(a.length / 1_000_000).toFixed(1)}M chars`;
  return `${phaseLabels[a.phase]} · ${ARCHIVE_REASON[a.reason]} · ${when} · ${size}`;
}

/** Phase output: the live log of the current phase, or one an earlier phase left, read-only. */
export function LogPanel({ task: t, preparing, canStart }: { task: DeliveryTask; preparing: boolean; canStart: boolean }) {
  // The log is read here alone, a piece at a time, with the live feed's lines after what was read.
  const { connected } = useWebSocket();
  const { data: current } = useTaskLog(t.id, connected);
  const log = current ? current.text + current.live : "";
  // "current" follows the live log; an archived log's id shows that one, read-only.
  const [logView, setLogView] = useState("current");
  const { data: archivedLogs = [] } = useArchivedLogs(t.id, t.phase);
  const viewingArchive = logView !== "current";
  const { data: archivedLog, isLoading: archivedLoading } = useArchivedLog(t.id, viewingArchive ? logView : null);
  const isRunning = t.phaseStatus === "RUNNING";
  return (
    <div className="max-h-[560px] overflow-y-auto rounded-xl bg-terminal p-4">
      <div className="mb-2 flex items-center justify-between gap-2">
        {archivedLogs.length > 0 ? (
          // Earlier phases' output is kept when the log is replaced; the list says whose, why it went and when.
          <select
            value={logView}
            onChange={(e) => setLogView(e.target.value)}
            aria-label="Which log to show"
            className="min-w-0 max-w-full truncate rounded border border-terminal-border bg-terminal-chip px-1.5 py-0.5 text-xs text-terminal-fg"
          >
            <option value="current">Phase Output — {phaseLabels[t.phase]} (current)</option>
            {archivedLogs.map((a) => (
              <option key={a.id} value={a.id}>
                {archivedLogLabel(a)}
              </option>
            ))}
          </select>
        ) : (
          <p className="text-xs text-terminal-muted">Phase Output — {phaseLabels[t.phase]}</p>
        )}
        {isRunning && !viewingArchive && <span className="flex-shrink-0 animate-pulse text-xs text-blue-400">● {preparing ? "Preparing..." : "Running..."}</span>}
      </div>
      {viewingArchive ? (
        archivedLoading ? (
          <p className="text-xs text-terminal-muted">Loading the archived log…</p>
        ) : archivedLog ? (
          <pre className="whitespace-pre-wrap font-mono text-xs text-terminal-fg">{archivedLog.log}</pre>
        ) : (
          <p className="text-xs text-terminal-muted">This log could not be read.</p>
        )
      ) : log ? (
        <pre className="whitespace-pre-wrap font-mono text-xs text-green-400">{log}</pre>
      ) : (
        <p className="text-xs text-terminal-muted">{canStart ? "Press Start to run the agent on this phase." : "No output yet."}</p>
      )}
    </div>
  );
}

/** Mirrors PhaseDocuments on the server, which decides which file names become documents at all. */
const DOC_PHASES: DeliveryPhase[] = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT"];

/** The phase whose document a task shows first: the current phase's when it has one, else the latest that has one. */
function defaultDocPhase(t: DeliveryTask, docs: PhaseDocument[]): string | null {
  if (docs.some((d) => d.phase === t.phase)) return t.phase;
  return [...DOC_PHASES].reverse().find((p) => docs.some((d) => d.phase === p)) ?? null;
}

const TOOL = "inline-flex h-8 items-center gap-1 rounded-md px-2 text-xs font-medium text-muted hover:bg-sunken hover:text-fg disabled:opacity-40 disabled:hover:bg-transparent";
const MENU_ITEM = "flex h-9 cursor-default select-none items-center gap-2.5 rounded-md px-2.5 text-[13px] text-gray-800 outline-none data-[highlighted]:bg-gray-100 data-[disabled]:opacity-50";

/**
 * Documents: the phases' documents as chips over the text, the repository when the phase wrote one in each, and the
 * document's tools — Preview, Summary, Edit, and in ⋯ Send to Jira and Download.
 */
export function DocumentsPanel({
  task: t,
  qa,
  docs,
  loading,
  failed,
  error,
  refetch,
  phase,
  onPhase,
}: {
  task: DeliveryTask;
  qa: boolean;
  docs: PhaseDocument[];
  loading: boolean;
  failed: boolean;
  error: unknown;
  refetch: () => void;
  phase: string | null;
  onPhase: (phase: string) => void;
}) {
  const id = t.id;
  const [repo, setRepo] = useState<string | null>(null);
  const [previewOpen, setPreviewOpen] = useState(false);
  // The document being edited by hand: which one, and the text and hash it was opened with — a refetch must not move the base.
  const [editing, setEditing] = useState<{ phase: string; repo: string; fileName: string; base: string; original: string } | null>(null);
  const [draft, setDraft] = useState("");
  // The short summary asked for last: of which document, as which text of it, and what came back. Never stored — shown only
  // on that document while it shows the text the summary was asked on or written from.
  const [summary, setSummary] = useState<{
    phase: string;
    repo: string;
    fileName: string;
    hash: string;
    text?: string;
    /** The hash of the text the server summarized: read when asked, it may be newer than the one shown then. */
    writtenFrom?: string;
    error?: string;
  } | null>(null);
  const summarizeDoc = useSummarizeDoc();
  const sendToJira = useSendDocToJira();

  if (loading) {
    return (
      <p className="flex items-center justify-center gap-2 rounded-xl border border-border bg-surface p-6 text-sm text-muted">
        <RefreshCw className="h-4 w-4 animate-spin" aria-hidden="true" /> Loading documents — they are read from the task's branch.
      </p>
    );
  }
  if (failed) {
    return (
      <div className="rounded-xl border border-border bg-surface p-6 text-center text-sm">
        {/* Without this, a failed request looked exactly like a task with no documents. */}
        <p className="flex items-center justify-center gap-2 text-amber-800">
          <AlertTriangle className="h-4 w-4" aria-hidden="true" />
          {apiErrorMessage(error, "Could not load documents")}
        </p>
        <button type="button" onClick={refetch} className="mt-3 inline-flex items-center gap-1.5 rounded-lg border border-border px-3 py-1.5 text-xs font-medium text-fg-2 hover:bg-sunken">
          <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" /> Retry
        </button>
      </div>
    );
  }
  if (docs.length === 0) {
    return <p className="rounded-xl border border-border bg-surface p-6 text-center text-sm text-muted">No phase documents yet — each phase writes its document as it completes.</p>;
  }

  const selectedPhase = phase && docs.some((d) => d.phase === phase) ? phase : defaultDocPhase(t, docs);
  const forPhase = selectedPhase ? docs.filter((d) => d.phase === selectedPhase) : [];
  const selected = (repo ? forPhase.find((d) => d.repo === repo) : undefined) ?? forPhase[0] ?? null;
  const editingSelected = !!editing && !!selected && editing.phase === selected.phase && editing.repo === selected.repo;
  // Only the document of the phase waiting for approval, and not while a start is being prepared — the server checks too.
  // One edit at a time: opening another document's would drop the draft of the one being edited.
  const editBlock = !selected
    ? null
    : t.actionRefusal
      ? t.actionRefusal
      : selected.phase !== t.phase
      ? "Only the document of the phase waiting for approval can be edited"
      : t.phaseStatus !== "WAITING_APPROVAL"
        ? "The document can be edited while its phase waits for approval"
        : t.preparingSince
          ? "A start is being prepared"
          : editing && !editingSelected
            ? `Save or cancel the edit of ${editing.repo}/${editing.fileName} first`
            : null;

  const askSummary = (doc: PhaseDocument) => {
    const asked = { phase: doc.phase, repo: doc.repo, fileName: doc.fileName, hash: doc.contentHash };
    setSummary(asked);
    summarizeDoc.mutate(
      { id, phase: doc.phase, repo: doc.repo },
      {
        // A later ask or a closed block has taken this one's place: its answer is dropped.
        onSuccess: (answer) => {
          setSummary((now) => (now === asked ? { ...asked, text: answer.summary, writtenFrom: answer.contentHash } : now));
          // The server read a newer text than the tab shows: the tab catches up rather than wait for its next poll.
          if (answer.contentHash !== asked.hash) refetch();
        },
        onError: (e) => setSummary((now) => (now === asked ? { ...asked, error: apiErrorMessage(e, "Could not write the summary") } : now)),
      },
    );
  };
  const summaryWriting = summary !== null && summary.text === undefined && summary.error === undefined;
  const summaryHere =
    summary &&
    selected &&
    !editingSelected &&
    summary.phase === selected.phase &&
    summary.repo === selected.repo &&
    (summary.hash === selected.contentHash || summary.writtenFrom === selected.contentHash)
      ? summary
      : null;

  return (
    <div className="overflow-hidden rounded-xl border border-border bg-surface">
      <nav aria-label="Phase documents" className="flex gap-1.5 overflow-x-auto border-b border-border-soft px-3 py-2.5 [scrollbar-width:none]">
        {DOC_PHASES.filter((p) => qa || !isQaPhase(p)).map((p) => {
          const has = docs.some((d) => d.phase === p);
          const current = selectedPhase === p;
          return (
            <button
              key={p}
              type="button"
              aria-current={current || undefined}
              aria-disabled={!has}
              onClick={() => has && onPhase(p)}
              className={cn(
                "h-8 shrink-0 rounded-full border px-3 text-[13px]",
                current ? "border-blue-200 bg-blue-50 font-semibold text-blue-700" : has ? "border-border font-medium text-fg-2 hover:bg-sunken" : "cursor-not-allowed border-border-soft text-faint",
              )}
            >
              {phaseLabels[p]}
            </button>
          );
        })}
      </nav>
      {forPhase.length > 1 && (
        <div className="flex flex-wrap items-center gap-1 border-b border-border-soft bg-surface-2 px-3 py-1.5">
          <span className="mr-1 text-[11px] text-faint">repository:</span>
          {forPhase.map((d) => (
            <button
              key={d.repo}
              type="button"
              aria-pressed={d.repo === selected?.repo}
              onClick={() => setRepo(d.repo)}
              className={cn("rounded px-2 py-1 font-mono text-[11px]", d.repo === selected?.repo ? "bg-blue-100 font-medium text-blue-700" : "text-gray-600 hover:bg-gray-100")}
            >
              {d.repo}
            </button>
          ))}
        </div>
      )}
      {selected && (
        <div className="flex max-h-[640px] min-w-0 flex-col">
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border-soft px-4 py-2">
            <div className="flex min-w-0 items-center gap-2">
              <span className="truncate font-mono text-xs text-muted">
                {selected.repo}/{selected.fileName}
              </span>
              <span
                className={cn(
                  "shrink-0 rounded px-1.5 py-0.5 text-[10px] font-medium",
                  selected.source === "s3" ? "bg-sky-100 text-sky-700" : selected.source === "disk" ? "bg-teal-100 text-teal-700" : selected.source === "worktree" ? "bg-green-100 text-green-700" : "bg-purple-100 text-purple-700",
                )}
              >
                {selected.source}
              </span>
            </div>
            <div className="flex items-center gap-0.5">
              <button type="button" onClick={() => setPreviewOpen(true)} className={TOOL} title="Open the document in a larger view">
                <Maximize2 className="h-3.5 w-3.5" aria-hidden="true" /> Preview
              </button>
              <button
                type="button"
                onClick={() => askSummary(selected)}
                disabled={summaryWriting || editingSelected}
                className={TOOL}
                // A summary runs Claude with no tools on the document alone: an organization without local sessions has it too.
                title={summaryWriting ? `A summary of ${summary?.repo}/${summary?.fileName} is being written` : editingSelected ? "Save or cancel the edit first" : "A short summary of this document: 10–20 lines of what matters most"}
              >
                <Sparkles className="h-3.5 w-3.5" aria-hidden="true" /> Summary
              </button>
              <Refusal reason={t.actionRefusal} side="bottom">
                {(refused) => (
                  <button
                    type="button"
                    {...refused}
                    onClick={() => {
                      if (editBlock != null) return;
                      setEditing({ phase: selected.phase, repo: selected.repo, fileName: selected.fileName, base: selected.contentHash, original: selected.content });
                      setDraft(selected.content);
                    }}
                    // A refusal keeps the button focusable, its reason the tooltip; the phase's own reasons stay a title.
                    disabled={(editBlock != null && !t.actionRefusal) || editingSelected}
                    className={cn(TOOL, t.actionRefusal && "cursor-not-allowed opacity-40 hover:bg-transparent")}
                    title={t.actionRefusal ? undefined : (editBlock ?? "Edit this document by hand")}
                  >
                    <Pencil className="h-3.5 w-3.5" aria-hidden="true" /> Edit
                  </button>
                )}
              </Refusal>
              <DropdownMenu.Root>
                <DropdownMenu.Trigger asChild>
                  <button type="button" aria-label="More document actions" className={cn(TOOL, "w-8 justify-center px-0")}>
                    <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
                  </button>
                </DropdownMenu.Trigger>
                <DropdownMenu.Portal>
                  <DropdownMenu.Content align="end" sideOffset={6} collisionPadding={8} className="z-50 min-w-48 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg">
                    {t.tracker === "JIRA" && (
                      <DropdownMenu.Item
                        className={MENU_ITEM}
                        disabled={sendToJira.isPending || !!t.actionRefusal}
                        title={t.actionRefusal ?? undefined}
                        aria-describedby={t.actionRefusal ? `send-to-jira-refused-${id}` : undefined}
                        onSelect={() => sendToJira.mutate({ id, phase: selected.phase, repo: selected.repo })}
                      >
                        <Send className="h-4 w-4 text-gray-500" aria-hidden="true" /> {sendToJira.isPending ? "Sending…" : "Send to Jira"}
                        {t.actionRefusal && (
                          <span id={`send-to-jira-refused-${id}`} hidden>
                            {t.actionRefusal}
                          </span>
                        )}
                      </DropdownMenu.Item>
                    )}
                    <DropdownMenu.Item
                      className={MENU_ITEM}
                      onSelect={() => void downloadFile(`/api/delivery/${id}/docs/${selected.phase}/download?repo=${encodeURIComponent(selected.repo)}`, `${selected.repo}-${selected.fileName}`)}
                    >
                      <Download className="h-4 w-4 text-gray-500" aria-hidden="true" /> Download
                    </DropdownMenu.Item>
                  </DropdownMenu.Content>
                </DropdownMenu.Portal>
              </DropdownMenu.Root>
            </div>
          </div>
          {summaryHere && (
            <Suspense fallback={<p className="border-b border-border-soft px-4 py-3 text-sm text-faint">Loading…</p>}>
              <DocSummary
                fileName={selected.fileName}
                text={summaryHere.text}
                error={summaryHere.error}
                newer={summaryHere.writtenFrom !== undefined && summaryHere.writtenFrom !== selected.contentHash}
                onRegenerate={() => askSummary(selected)}
                onClose={() => setSummary(null)}
              />
            </Suspense>
          )}
          {editingSelected && editing ? (
            <DocEditor
              taskId={id}
              doc={selected}
              base={editing.base}
              original={editing.original}
              draft={draft}
              onDraft={setDraft}
              // Closes this edit only: a save that finishes after the person moved on must not close one opened since.
              onClose={() => setEditing((now) => (now === editing ? null : now))}
            />
          ) : (
            <div className="flex-1 overflow-y-auto p-4">
              <pre className="whitespace-pre-wrap break-words font-mono text-sm leading-relaxed text-fg">{selected.content}</pre>
            </div>
          )}
          {previewOpen && (
            <Suspense fallback={<div className="fixed inset-0 z-50 flex items-center justify-center bg-surface text-sm text-faint">Loading…</div>}>
              <DocPreviewModal repo={selected.repo} fileName={selected.fileName} source={selected.source} content={editingSelected ? draft : selected.content} onClose={() => setPreviewOpen(false)} />
            </Suspense>
          )}
        </div>
      )}
    </div>
  );
}

/** Acceptance bugs, each with its AI fix, the fix's pull requests and Retry, Rework and Request changes. */
export function BugsPanel({ task: t, approvalThreshold, jiraHref }: { task: DeliveryTask; approvalThreshold: number; jiraHref: (key: string) => string | undefined }) {
  const id = t.id;
  const { data: bugs = [] } = useTaskBugs(id);
  const { data: bugFixes = [] } = useBugFixes(id);
  const fixByBug = new Map(bugFixes.map((f: BugFix) => [f.bugKey, f]));
  const refreshBugFixes = useRefreshBugFixes();
  const retryBugFix = useRetryBugFix();
  const reworkBugFix = useReworkBugFix();
  const requestBugFixChanges = useRequestBugFixChanges();
  const fullReworkBugFix = useFullReworkBugFix();
  const [changesForBug, setChangesForBug] = useState<string | null>(null);
  const small = "inline-flex items-center gap-1 rounded bg-amber-50 px-2 py-1 text-amber-800 hover:bg-amber-100 disabled:opacity-50";
  // Why you may not act on the task at all, by the server's rule: every bug action says it.
  const refusal = t.actionRefusal ?? null;
  const bugAction = (label: string, onClick: () => void, pending: boolean, title?: string) => (
    <Refusal reason={refusal}>
      {(refused: RefusedProps) => (
        <button
          type="button"
          {...refused}
          onClick={() => !refusal && onClick()}
          disabled={pending}
          title={refusal ? undefined : title}
          className={cn(small, refusal && "cursor-not-allowed opacity-50 hover:bg-amber-50")}
        >
          <RefreshCw className="h-3 w-3" aria-hidden="true" /> {label}
        </button>
      )}
    </Refusal>
  );
  return (
    <div className="overflow-hidden rounded-xl border border-border bg-surface">
      {/* A task with no Jira issue behind it keeps its bugs in Cruise: QA files them here. */}
      {t.tracker !== "JIRA" && isQaPhase(t.phase) && <ReportBugForm taskId={id} refusal={refusal} />}
      {bugFixes.some((f) => f.prs.length > 0) && (
        <div className="flex items-center justify-end border-b border-border-soft px-4 py-2">
          <Refusal reason={refusal} side="left">
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => !refusal && refreshBugFixes.mutate(id)}
                disabled={refreshBugFixes.isPending}
                title={
                  refusal
                    ? undefined
                    : "Re-read the fix pull requests on GitHub now — merged, closed or reopened, and who approves them. A fix with none left open moves its bug to QA when one of them was merged."
                }
                className={cn("inline-flex items-center gap-1 text-[13px] font-medium disabled:opacity-50", refusal ? "cursor-not-allowed text-faint" : "text-link hover:underline")}
              >
                <RefreshCw className={cn("h-3.5 w-3.5", refreshBugFixes.isPending && "animate-spin")} aria-hidden="true" />
                Refresh
              </button>
            )}
          </Refusal>
        </div>
      )}
      {bugs.length === 0 ? (
        <div className="flex flex-col items-center gap-1.5 px-5 py-8 text-center">
          <p className="font-semibold text-fg">No bugs linked to {t.issueKey} yet</p>
          <p className="max-w-[460px] text-[13px] text-muted">Bugs QA files show up here, each with its AI fix, its pull request and Retry, Rework and Request changes.</p>
        </div>
      ) : (
        <ul className="divide-y divide-border-soft">
          {bugs.map((b) => {
            const fix = fixByBug.get(b.key);
            return (
              <li key={b.key} className="px-4 py-3">
                <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
                  {t.tracker !== "JIRA" ? (
                    <span className="shrink-0 font-mono text-sm font-medium text-fg">{b.key}</span>
                  ) : (
                    <a href={jiraHref(b.key)} target="_blank" rel="noopener noreferrer" className="shrink-0 font-mono text-sm font-medium text-link hover:underline">
                      {b.key}
                    </a>
                  )}
                  <span className="min-w-0 flex-[1_1_200px] truncate text-sm text-fg">{b.summary}</span>
                  <span className="shrink-0 rounded bg-gray-100 px-2 py-0.5 text-xs text-gray-600">{b.issueType}</span>
                  <span className="shrink-0 rounded bg-blue-50 px-2 py-0.5 text-xs text-blue-700">{b.status}</span>
                  <span className="w-24 shrink-0 truncate text-right text-xs text-muted">{b.assignee ?? "—"}</span>
                </div>
                {fix && (
                  <div className="mt-1.5 pl-1">
                    <div className="flex flex-wrap items-center gap-2 text-xs">
                      <span className="rounded bg-purple-50 px-2 py-0.5 text-purple-700">AI fix: {fix.status}</span>
                      {fix.reworkCount > 0 && <span className="rounded bg-purple-50 px-2 py-0.5 text-purple-700">rework #{fix.reworkCount}</span>}
                      {fix.startedAt && (
                        <span className="text-faint">
                          {fix.mergedAt ? `fixed in ${formatDuration(fix.startedAt, fix.mergedAt) ?? "—"}` : `running ${formatDuration(fix.startedAt, new Date().toISOString()) ?? "0s"}`}
                        </span>
                      )}
                      {fix.status === "RUNNING" && <IdleBadge since={fix.updatedAt} />}
                      {fix.prs.map((pr) =>
                        pr.prUrl ? (
                          <span key={pr.prUrl} className="inline-flex items-center gap-1">
                            <a href={pr.prUrl} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 text-link hover:underline">
                              {pr.repo} {pr.prUrl.replace(/.*\/pull\//, "PR #")}
                              {pr.merged ? " ✓" : ""}
                              <ExternalLink className="h-3 w-3" aria-hidden="true" />
                            </a>
                            {pr.closed && (
                              <span className="text-faint" title="Closed on GitHub without being merged — it no longer holds the bug back">
                                (closed)
                              </span>
                            )}
                            {!pr.merged && !pr.closed && (
                              <span
                                title={pr.approvalCount >= approvalThreshold && pr.humanApprovalCount === 0 ? "Waiting for a human approval — a fix approved only by bots is not merged" : undefined}
                                className={cn(
                                  pr.approvalCount >= approvalThreshold && pr.humanApprovalCount === 0
                                    ? "font-medium text-amber-800"
                                    : pr.approvalCount >= approvalThreshold
                                      ? "font-medium text-green-700"
                                      : "text-muted",
                                )}
                              >
                                ({pr.approvalCount}/{approvalThreshold} approved
                                {pr.approvalCount > 0 ? `, ${pr.humanApprovalCount} human` : ""})
                              </span>
                            )}
                          </span>
                        ) : null,
                      )}
                      {fix.status === "FAILED" && bugAction("Retry", () => retryBugFix.mutate({ taskId: id, bugKey: b.key }), retryBugFix.isPending)}
                      {fix.status === "MERGED" &&
                        bugAction(
                          "Rework",
                          () => reworkBugFix.mutate({ taskId: id, bugKey: b.key }),
                          reworkBugFix.isPending,
                          "QA says it is still broken? Start a fresh fix attempt (new -rN branch and PR) with the latest Jira comments and screenshots.",
                        )}
                      {(fix.status === "MONITORING" || fix.status === "MERGED") && bugAction("Request changes", () => setChangesForBug(b.key), false)}
                    </div>
                    {fix.logOutput && (
                      <details className="mt-1">
                        <summary className="cursor-pointer text-xs text-muted hover:text-fg">AI fix log</summary>
                        <pre className="mt-1 max-h-80 overflow-auto whitespace-pre-wrap rounded bg-terminal p-2 text-[11px] leading-relaxed text-terminal-fg">{fix.logOutput}</pre>
                      </details>
                    )}
                    {fix.fixReport && (
                      <details className="mt-1">
                        <summary className="cursor-pointer text-xs text-muted hover:text-fg">Fix report</summary>
                        <div className="mt-1 whitespace-pre-wrap rounded border border-border bg-surface p-2 text-xs text-fg">{fix.fixReport}</div>
                      </details>
                    )}
                    {fix.feedback && fix.feedback.length > 0 && (
                      <details className="mt-1">
                        <summary className="cursor-pointer text-xs text-muted hover:text-fg">Change requests ({fix.feedback.length})</summary>
                        <div className="mt-1 space-y-1.5">
                          {fix.feedback.map((f, i) => (
                            <div key={i} className="rounded border border-border bg-surface p-2">
                              <div className="mb-1 flex items-center gap-2 text-[11px]">
                                <span className={cn("rounded-full px-2 py-0.5 font-medium", f.source === "HUMAN" ? "bg-amber-100 text-amber-700" : "bg-blue-100 text-blue-700")}>{f.source}</span>
                                <span className="text-gray-600">{f.author ?? "unknown"}</span>
                                {f.createdAt && <span className="text-faint">· {new Date(f.createdAt).toLocaleString()}</span>}
                              </div>
                              <p className="whitespace-pre-wrap text-xs text-fg">{f.comment}</p>
                            </div>
                          ))}
                        </div>
                      </details>
                    )}
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      )}
      {changesForBug && (
        <RequestChangesDialog
          title={changesForBug}
          context="bugfix"
          isPending={requestBugFixChanges.isPending || fullReworkBugFix.isPending}
          onClose={() => setChangesForBug(null)}
          onSubmitReview={(comment) => {
            requestBugFixChanges.mutate({ taskId: id, bugKey: changesForBug, comment });
            setChangesForBug(null);
          }}
          onSubmitFullRework={(comment) => {
            fullReworkBugFix.mutate({ taskId: id, bugKey: changesForBug, comment });
            setChangesForBug(null);
          }}
        />
      )}
    </div>
  );
}

export function InsightsList({ items }: { items: InsightInfo[] }) {
  if (items.length === 0) {
    return (
      <div className="rounded-xl border border-border bg-surface p-6 text-center text-sm text-muted">
        No insights yet. They are taken from what the skills report in a phase that runs with its skills on.
      </div>
    );
  }
  return (
    <div className="space-y-3">
      {items.map((ins, i) => (
        <div key={i} className="rounded-xl border border-border bg-surface p-4">
          <div className="mb-2 flex flex-wrap items-center gap-2 text-xs">
            <span className="rounded-full bg-purple-100 px-2 py-0.5 font-medium text-purple-700">{phaseLabels[ins.phase]}</span>
            <code className="rounded bg-gray-100 px-1.5 py-0.5 font-mono text-[11px] text-gray-700">{ins.source}</code>
            {ins.createdAt && <span className="text-faint">· {new Date(ins.createdAt).toLocaleString()}</span>}
          </div>
          <p className="whitespace-pre-wrap text-sm leading-relaxed text-fg">{ins.summary}</p>
        </div>
      ))}
    </div>
  );
}

export function FeedbackHistory({ items }: { items: FeedbackInfo[] }) {
  if (items.length === 0) {
    return <div className="rounded-xl border border-border bg-surface p-6 text-center text-sm text-muted">No change requests yet.</div>;
  }
  return (
    <div className="space-y-3">
      {items.map((f, i) => (
        <div key={i} className="rounded-xl border border-border bg-surface p-4">
          <div className="mb-2 flex flex-wrap items-center gap-2 text-xs">
            <span className="rounded-full bg-amber-100 px-2 py-0.5 font-medium text-amber-700">{phaseLabels[f.phase]}</span>
            <span className="text-gray-600">{f.author ?? "unknown"}</span>
            {f.createdAt && <span className="text-faint">· {new Date(f.createdAt).toLocaleString()}</span>}
            {f.repos && <span className="rounded-full bg-gray-100 px-2 py-0.5 font-mono text-[10px] text-gray-600">{f.repos.join(", ")}</span>}
          </div>
          <pre className="whitespace-pre-wrap font-sans text-sm leading-relaxed text-fg">{f.comment}</pre>
        </div>
      ))}
    </div>
  );
}

/** The tooltip-wrapped LIVE mark of the Phase output tab while a session streams. */
export function LiveMark() {
  return (
    <Tooltip content="The log streams live while the session runs." side="bottom">
      <span className="inline-flex items-center gap-1 text-[10px] font-semibold text-red-700">
        <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-red-500" aria-hidden="true" /> LIVE
      </span>
    </Tooltip>
  );
}
