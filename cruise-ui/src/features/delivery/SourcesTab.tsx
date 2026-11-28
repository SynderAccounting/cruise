import { useEffect, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { AlertTriangle, Download, FileText, Image as ImageIcon, Loader2, Plus, RefreshCw, Trash2, X } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { Markdown } from "@/shared/ui/Markdown";
import { Tooltip } from "@/shared/ui/Tooltip";
import { Refusal } from "@/shared/ui/Refusal";
import { useToast } from "@/shared/hooks/useToast";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { downloadFile } from "@/shared/api/download";
import {
  deliveryApi,
  type PhaseReading,
  type SnapshotStatus,
  type SnapshotSummary,
  type SourceItemKind,
  type SourceItemView,
  type SourceKind,
} from "./api";
import { useChooseSnapshotReading, useDeleteSnapshot, useRefreshSources, useRequestSource, useSnapshot, useTaskSources } from "./hooks";
import { useIntegrationAvailable, useQaAvailable } from "@/features/organization/hooks";

const statusStyle: Record<SnapshotStatus, string> = {
  QUEUED: "bg-blue-100 text-blue-700",
  COLLECTING: "bg-blue-100 text-blue-700",
  READY: "bg-green-100 text-green-700",
  PARTIAL: "bg-amber-100 text-amber-800",
  FAILED: "bg-red-100 text-red-700",
};

const statusHint: Record<SnapshotStatus, string> = {
  QUEUED: "Waiting for a collector thread.",
  COLLECTING: "The collector is taking the task's sources now.",
  READY: "Everything the snapshot wanted is in it.",
  PARTIAL: "The ticket is in it, and something it wanted is not — each one is listed under Not loaded, with the reason.",
  FAILED: "The issue itself could not be read from Jira, so the snapshot holds nothing.",
};

const kindLabel: Record<SourceItemKind, string> = {
  JIRA_ISSUE: "Ticket",
  JIRA_ATTACHMENT: "Attachment",
  JIRA_LINKED_ISSUE: "Linked issue",
  FIGMA: "Figma",
  REPOSITORY: "Repository",
  CONFLUENCE_PAGE: "Confluence page",
  DATA_API: "Data API",
  LOGS: "Logs",
};

const triggerLabel: Record<SnapshotSummary["trigger"], string> = {
  PHASE_START: "a phase start",
  REFRESH: "Refresh",
  FULL_REWORK: "a full rework from the first phase",
  AGENT: "an agent",
};

const IMAGE = /\.(png|jpe?g|gif|webp)$/i;

/** What one may ask the collector for beyond a Jira issue, by the integration that loads it — those the organization may use. */
const ASKABLE: [integration: string, what: string][] = [
  ["FIGMA", "a design"],
  ["CONFLUENCE", "a page"],
  ["DATA_API", "API data"],
  ["CLOUDWATCH", "log lines"],
];

/** How long the tab keeps looking for a source it asked for before it leaves it to the usual refresh. */
const WAIT_FOR_REQUEST_MS = 120_000;

function when(iso: string | null): string {
  return iso ? new Date(iso).toLocaleString() : "—";
}

function size(bytes: number | null): string {
  if (bytes == null) return "";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/**
 * Where [href], written in the snapshot file at [from], points inside the snapshot — or null for a link that leaves it
 * (another site, an absolute path, an anchor), which the browser opens as usual.
 */
function resolveSnapshotPath(from: string, href: string): string | null {
  if (/^[a-z][a-z0-9+.-]*:/i.test(href) || href.startsWith("/") || href.startsWith("#")) return null;
  const base = from.includes("/") ? from.slice(0, from.lastIndexOf("/") + 1) : "";
  const parts: string[] = [];
  for (const part of (base + href.split("#")[0].split("?")[0]).split("/")) {
    if (part === "" || part === ".") continue;
    if (part === "..") {
      if (parts.length === 0) return null;
      parts.pop();
      continue;
    }
    parts.push(part);
  }
  if (parts.length === 0) return null;
  try {
    return parts.map(decodeURIComponent).join("/");
  } catch {
    return parts.join("/");
  }
}

/** A picture of a snapshot, fetched through the API client: a plain <img> would ask without the token. */
function SnapshotImage({ taskId, number, path, alt }: { taskId: string; number: number; path: string; alt: string }) {
  const [url, setUrl] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let alive = true;
    let made: string | null = null;
    deliveryApi
      .getSourceBlob(taskId, number, path)
      .then((blob) => {
        if (!alive) return;
        made = URL.createObjectURL(blob);
        setUrl(made);
      })
      .catch(() => alive && setFailed(true));
    return () => {
      alive = false;
      if (made) URL.revokeObjectURL(made);
    };
  }, [taskId, number, path]);

  if (failed) return <span className="text-xs text-red-700">[{alt || path}: could not be loaded]</span>;
  if (!url) return <span className="text-xs text-gray-400">[{alt || path}]</span>;
  return <img src={url} alt={alt} className="max-w-full rounded border border-gray-200 my-2" />;
}

/** One file of a snapshot: markdown rendered with its pictures, a picture shown, anything else to download. */
function SnapshotFileViewer({
  taskId,
  number,
  path,
  onOpen,
  onClose,
}: {
  taskId: string;
  number: number;
  path: string;
  onOpen: (path: string) => void;
  onClose: () => void;
}) {
  const markdown = path.toLowerCase().endsWith(".md");
  const text = useQuery({
    queryKey: ["delivery", taskId, "sources", number, "file", path],
    queryFn: () => deliveryApi.getSourceText(taskId, number, path),
    enabled: markdown,
    staleTime: Infinity, // a snapshot never changes
  });
  const url = deliveryApi.sourceFileUrl(taskId, number, path);

  return (
    <div className="border-t border-gray-200 p-4">
      <div className="flex items-center gap-2 mb-3">
        <FileText className="w-4 h-4 text-gray-500" />
        <code className="text-xs text-gray-700">snap-{number}/{path}</code>
        <button
          type="button"
          onClick={() => downloadFile(url)}
          className="ml-auto inline-flex items-center gap-1 px-2 py-1 text-xs text-gray-700 bg-gray-100 rounded hover:bg-gray-200"
        >
          <Download className="w-3.5 h-3.5" /> Download
        </button>
        <button type="button" onClick={onClose} className="p-1 text-gray-500 hover:text-gray-700" aria-label="Close the file">
          <X className="w-4 h-4" />
        </button>
      </div>
      {markdown ? (
        text.isLoading ? (
          <p className="flex items-center gap-2 text-sm text-gray-500">
            <Loader2 className="w-4 h-4 animate-spin" /> Loading…
          </p>
        ) : text.isError ? (
          <p className="text-sm text-red-700">{apiErrorMessage(text.error, `Could not open ${path}`)}</p>
        ) : (
          <div className="max-w-none">
            <Markdown
              content={text.data ?? ""}
              renderImage={(src, alt) => {
                const target = resolveSnapshotPath(path, src);
                return target ? <SnapshotImage taskId={taskId} number={number} path={target} alt={alt} /> : null;
              }}
              onLink={(href) => {
                const target = resolveSnapshotPath(path, href);
                if (!target) return false;
                onOpen(target);
                return true;
              }}
            />
          </div>
        )
      ) : IMAGE.test(path) ? (
        <SnapshotImage taskId={taskId} number={number} path={path} alt={path} />
      ) : (
        <p className="text-sm text-gray-600">This file is not shown here — use Download.</p>
      )}
    </div>
  );
}

/**
 * The card's Sources tab: everything the source collector took for the task — the ticket as ticket.md, its attachments,
 * the commit each repository was read at — and what it wanted and could not load. Nothing reads a snapshot but the people
 * looking at this tab yet; the phases will, once they move onto it.
 */
/** [refusal]: why you may not act on the task at all, by the server's rule — reading stays open, every change says it. */
export function SourcesTab({ taskId, refusal }: { taskId: string; refusal: string | null }) {
  const { data, isLoading, error } = useTaskSources(taskId);
  const refresh = useRefreshSources(taskId);
  const del = useDeleteSnapshot(taskId);
  const queryClient = useQueryClient();
  const available = useIntegrationAvailable();
  const askable = ["a Jira issue", ...ASKABLE.filter(([integration]) => available(integration)).map(([, what]) => what)].join(", ");
  const [picked, setPicked] = useState<number | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [asking, setAsking] = useState(false);
  /** A source asked for and not yet in the snapshot shown, and since when: the tab looks for it every few seconds. */
  const [waiting, setWaiting] = useState<{ sourceId: string; since: number } | null>(null);
  const older = useSnapshot(taskId, picked);
  const shown = picked != null && older.data ? older.data : data?.current;
  const arrived = waiting != null && (shown?.items.some((i) => i.sourceId === waiting.sourceId) ?? false);

  useEffect(() => {
    if (!waiting || arrived) return;
    const timer = setInterval(() => {
      if (Date.now() - waiting.since > WAIT_FOR_REQUEST_MS) setWaiting(null);
      else queryClient.invalidateQueries({ queryKey: ["delivery", taskId, "sources"] });
    }, 3_000);
    return () => clearInterval(timer);
  }, [waiting, arrived, queryClient, taskId]);

  if (isLoading) {
    return (
      <p className="flex items-center justify-center gap-2 p-6 text-sm text-gray-500">
        <Loader2 className="w-4 h-4 animate-spin" /> Loading sources…
      </p>
    );
  }
  if (error || !data) {
    return <p className="p-6 text-sm text-red-700">{apiErrorMessage(error, "Could not read the task's sources")}</p>;
  }

  const detail = shown ?? null;
  const snapshot = detail?.snapshot ?? null;
  const active = data.snapshots[0] && (data.snapshots[0].status === "QUEUED" || data.snapshots[0].status === "COLLECTING");
  const loaded = detail?.items.filter((i) => i.status === "LOADED") ?? [];
  const missing = detail?.items.filter((i) => i.status === "NOT_LOADED") ?? [];
  const refreshBlocked = refusal
    ? refusal
    : !data.collector.enabled
      ? "The source collector is off."
    : active
      ? "A snapshot is being collected now."
      : null;
  // A request goes into the newest snapshot that finished — READY or PARTIAL — never one still being collected.
  const target = data.snapshots.find((s) => s.status === "READY" || s.status === "PARTIAL") ?? null;
  const askBlocked = refusal
    ? refusal
    : !target
      ? "There is no finished snapshot to add to — Refresh collects one."
    : active
      ? "A snapshot is being collected now."
      : data.kinds.length === 0
        ? "There is nothing this portal can load on request."
        : null;

  const doDelete = () => {
    if (!snapshot) return;
    const number = snapshot.number;
    if (!window.confirm(`Delete snapshot ${number}? Its items and its files are removed for good.`)) return;
    del.mutate(number, {
      onSuccess: () => {
        setPicked(null);
        setOpen(null);
        setWaiting(null);
        useToast.getState().add({ type: "success", title: `Snapshot ${number} deleted`, message: "Its items and its files are gone." });
      },
      onError: (e) =>
        useToast.getState().add({ type: "error", title: "Not deleted", message: apiErrorMessage(e, `Could not delete snapshot ${number}`) }),
    });
  };

  const doRefresh = () =>
    refresh.mutate(undefined, {
      onSuccess: () => {
        setPicked(null);
        setOpen(null);
      },
      onError: (e) =>
        useToast.getState().add({ type: "error", title: "Refresh failed", message: apiErrorMessage(e, "Could not ask for a new snapshot") }),
    });

  return (
    <div className="bg-surface rounded-lg border border-gray-200">
      <div className="flex flex-wrap items-center gap-2 p-4 border-b border-gray-200">
        {snapshot ? (
          <>
            <span className="text-sm font-medium text-gray-700">Snapshot {snapshot.number}</span>
            <Tooltip content={statusHint[snapshot.status]} side="bottom">
              <span className={cn("inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[11px] font-medium", statusStyle[snapshot.status])}>
                {(snapshot.status === "QUEUED" || snapshot.status === "COLLECTING") && <Loader2 className="w-3 h-3 animate-spin" />}
                {snapshot.status.toLowerCase()}
              </span>
            </Tooltip>
            <span className="text-xs text-gray-500">
              {snapshot.finishedAt ? `collected ${when(snapshot.finishedAt)}` : `asked for ${when(snapshot.queuedAt)}`} — by{" "}
              {triggerLabel[snapshot.trigger]}
              {snapshot.trigger === "REFRESH" || snapshot.trigger === "AGENT" ? ` (${snapshot.requestedBy})` : ""}
            </span>
          </>
        ) : (
          <span className="text-sm text-gray-600">No snapshot of this task yet.</span>
        )}
        {snapshot && (
          <Refusal
            reason={refusal}
            hint={
              snapshot.status === "QUEUED" || snapshot.status === "COLLECTING"
                ? "It is being collected — wait for it to finish."
                : `Delete snapshot ${snapshot.number} — its items and its files. This cannot be undone.`
            }
            side="bottom"
          >
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => !refusal && doDelete()}
                disabled={snapshot.status === "QUEUED" || snapshot.status === "COLLECTING" || del.isPending}
                aria-label={`Delete snapshot ${snapshot.number}`}
                className={cn("p-1 text-gray-400 disabled:opacity-40", refusal ? "cursor-not-allowed opacity-40" : "hover:text-red-700")}
              >
                {del.isPending ? <Loader2 className="w-3.5 h-3.5 animate-spin" /> : <Trash2 className="w-3.5 h-3.5" />}
              </button>
            )}
          </Refusal>
        )}
        {data.snapshots.length > 1 && (
          <select
            className="text-xs border border-gray-300 rounded px-1.5 py-1"
            value={picked ?? data.snapshots[0].number}
            onChange={(e) => {
              const n = Number(e.target.value);
              setPicked(n === data.snapshots[0].number ? null : n);
              setOpen(null);
              setWaiting(null);
            }}
            aria-label="Snapshot"
          >
            {data.snapshots.map((s) => (
              <option key={s.number} value={s.number}>
                Snapshot {s.number} — {s.status.toLowerCase()}
              </option>
            ))}
          </select>
        )}
        <div className="ml-auto flex items-center gap-2">
          <Refusal
            reason={refusal}
            hint={askBlocked ?? `Ask the collector for one more source — ${askable} — into snapshot ${target?.number}.`}
            side="bottom"
          >
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => askBlocked == null && setAsking((on) => !on)}
                // A refusal keeps the button focusable, its reason the tooltip; the snapshot's own reasons disable it.
                disabled={askBlocked != null && !refusal}
                className={cn(
                  "inline-flex items-center gap-1.5 px-2.5 py-1 text-xs font-medium text-gray-700 bg-gray-100 rounded-md disabled:opacity-50",
                  refusal ? "cursor-not-allowed opacity-50" : "hover:bg-gray-200",
                )}
              >
                <Plus className="w-3.5 h-3.5" /> Ask for a source
              </button>
            )}
          </Refusal>
          <Refusal reason={refusal} hint={refreshBlocked ?? "Collect the task's sources again — a new snapshot; this one stays as it is."} side="bottom">
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => refreshBlocked == null && doRefresh()}
                disabled={(refreshBlocked != null && !refusal) || refresh.isPending}
                className={cn(
                  "inline-flex items-center gap-1.5 px-2.5 py-1 text-xs font-medium text-gray-700 bg-gray-100 rounded-md disabled:opacity-50",
                  refusal ? "cursor-not-allowed opacity-50" : "hover:bg-gray-200",
                )}
              >
                <RefreshCw className={cn("w-3.5 h-3.5", refresh.isPending && "animate-spin")} /> Refresh
              </button>
            )}
          </Refusal>
        </div>
      </div>

      {data.reading && <PhaseReadingLine taskId={taskId} reading={data.reading} refusal={refusal} />}

      {asking && askBlocked == null && target && (
        <AskForSource
          taskId={taskId}
          kinds={data.kinds}
          snapshot={target.number}
          onAsked={(sourceId) => {
            setWaiting({ sourceId, since: Date.now() });
            setPicked(target.number === data.snapshots[0].number ? null : target.number);
            setOpen(null);
          }}
          onClose={() => setAsking(false)}
        />
      )}
      {waiting && !arrived && (
        <p className="mx-4 mt-3 flex items-center gap-2 text-xs text-gray-500">
          <Loader2 className="w-3.5 h-3.5 animate-spin" /> Loading {waiting.sourceId} — it shows below, under Loaded or Not loaded, once the
          collector is done.
        </p>
      )}

      {!data.collector.enabled && (
        <div className="m-4 p-3 rounded-md border border-amber-200 bg-amber-50 text-xs text-amber-800">
          The source collector is off — the platform's administrator switches it on under Platform admin → Platform settings → Sources → Collector (enabled).
          {data.collector.problem && <> Its setting cannot be used: {data.collector.problem}</>}
        </div>
      )}
      {snapshot?.staleSince && (
        <div className="m-4 flex items-center gap-2 text-xs text-amber-800">
          <AlertTriangle className="w-4 h-4" /> Jira changed since this snapshot was collected (noticed {when(snapshot.staleSince)}). Refresh
          collects a new one.
        </div>
      )}
      {snapshot?.error && <div className="m-4 text-xs text-red-700">{snapshot.error}</div>}
      {!snapshot && data.collector.enabled && (
        <p className="m-4 text-xs text-gray-500">
          Refresh collects one{data.collector.collectOnPhaseStart ? ", and so does the task's next phase start" : ""}.
        </p>
      )}

      {loaded.length > 0 && (
        <ItemTable
          title="Loaded"
          items={loaded}
          onOpen={(path) => setOpen(path)}
          openPath={open}
        />
      )}
      {missing.length > 0 && <ItemTable title="Not loaded" items={missing} />}

      {snapshot && open && (
        <SnapshotFileViewer taskId={taskId} number={snapshot.number} path={open} onOpen={setOpen} onClose={() => setOpen(null)} />
      )}
    </div>
  );
}

/**
 * Whether the task's phases read its snapshot besides the Jira excerpt: a switch while Settings → Sources → Phases is
 * per-task, a line saying what the setting decided otherwise.
 */
function PhaseReadingLine({ taskId, reading, refusal }: { taskId: string; reading: PhaseReading; refusal: string | null }) {
  const choose = useChooseSnapshotReading(taskId);
  const qa = useQaAvailable();
  const wait =
    reading.waitSeconds > 0
      ? `A phase start with no finished snapshot asks for one and waits up to ${reading.waitSeconds} s for it, then reads the excerpt alone.`
      : "A phase start with no finished snapshot reads the excerpt alone.";

  if (reading.mode !== "per-task") {
    return (
      <p className="mx-4 mt-3 text-xs text-gray-500">
        {reading.mode === "all"
          ? `Every phase of this task reads its newest finished snapshot together with the Jira excerpt — Settings → Sources → Phases is "all". ${wait}`
          : 'The phases of this task read the Jira excerpt alone — Settings → Sources → Phases is "off".'}
      </p>
    );
  }
  return (
    <label className="mx-4 mt-3 flex items-start gap-2 text-xs text-gray-700" title={refusal ?? undefined}>
      <input
        type="checkbox"
        className="mt-0.5"
        checked={reading.chosen}
        disabled={choose.isPending || !!refusal}
        aria-describedby={refusal ? `phase-reading-refused-${taskId}` : undefined}
        onChange={(e) =>
          choose.mutate(e.target.checked, {
            onError: (err) =>
              useToast.getState().add({ type: "error", title: "Not changed", message: apiErrorMessage(err, "Could not change what the phases read") }),
          })
        }
      />
      <span>
        This task&apos;s phases read its snapshot together with the Jira excerpt — from the next phase start on: the analysis, Implement
        {qa ? ", Review and QA" : " and Review"}, the agents&apos; work orders included.{" "}
        <span className="text-gray-500">{reading.chosen ? wait : 'Settings → Sources → Phases is "per-task": off until switched on here.'}</span>
        {refusal && (
          <span id={`phase-reading-refused-${taskId}`} className="block text-gray-500">
            {refusal}
          </span>
        )}
      </span>
    </label>
  );
}

/** The form a person asks the collector with: one of the kinds the portal can load now, what it is, and why it matters. */
function AskForSource({
  taskId,
  kinds,
  snapshot,
  onAsked,
  onClose,
}: {
  taskId: string;
  kinds: SourceKind[];
  snapshot: number;
  onAsked: (sourceId: string) => void;
  onClose: () => void;
}) {
  const ask = useRequestSource(taskId);
  const [kind, setKind] = useState(kinds[0]?.kind ?? "");
  const [ref, setRef] = useState("");
  const [reason, setReason] = useState("");
  const hint = kinds.find((k) => k.kind === kind)?.ref ?? "";
  const ready = kind !== "" && ref.trim() !== "" && reason.trim() !== "" && !ask.isPending;

  const submit = () =>
    ask.mutate(
      { kind, ref: ref.trim(), reason: reason.trim() },
      {
        onSuccess: (answer) => {
          useToast.getState().add(
            answer.status === "LOADED"
              ? { type: "info", title: "Already in the snapshot", message: answer.id }
              : { type: "success", title: "Asked for", message: `${answer.id} — the collector is loading it` },
          );
          setRef("");
          setReason("");
          onAsked(answer.id);
        },
        onError: (e) => useToast.getState().add({ type: "error", title: "Not asked for", message: apiErrorMessage(e, "The collector cannot load that") }),
      },
    );

  return (
    <form
      className="m-4 p-3 rounded-md border border-gray-200 bg-gray-50"
      onSubmit={(e) => {
        e.preventDefault();
        if (ready) submit();
      }}
    >
      <div className="flex items-center gap-2 mb-2">
        <span className="text-xs font-medium text-gray-700">Ask for a source — into snapshot {snapshot}</span>
        <button type="button" onClick={onClose} className="ml-auto p-1 text-gray-500 hover:text-gray-700" aria-label="Close the form">
          <X className="w-3.5 h-3.5" />
        </button>
      </div>
      <div className="flex flex-wrap items-start gap-2">
        <select
          value={kind}
          onChange={(e) => setKind(e.target.value)}
          aria-label="Kind of source"
          className="text-xs border border-gray-300 rounded px-1.5 py-1.5 bg-surface"
        >
          {kinds.map((k) => (
            <option key={k.kind} value={k.kind}>
              {k.kind}
            </option>
          ))}
        </select>
        <input
          value={ref}
          onChange={(e) => setRef(e.target.value)}
          placeholder={hint}
          aria-label="Which one"
          className="flex-1 min-w-[16rem] text-xs border border-gray-300 rounded px-2 py-1.5"
        />
        <input
          value={reason}
          onChange={(e) => setReason(e.target.value)}
          placeholder="Why it matters"
          aria-label="Why it matters"
          maxLength={500}
          className="flex-1 min-w-[16rem] text-xs border border-gray-300 rounded px-2 py-1.5"
        />
        <button
          type="submit"
          disabled={!ready}
          className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {ask.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />} Ask
        </button>
      </div>
      <p className="mt-2 text-[11px] text-gray-500">{hint && <>Which one: {hint}. </>}It is recorded under your name, with your reason.</p>
    </form>
  );
}

function ItemTable({
  title,
  items,
  onOpen,
  openPath,
}: {
  title: string;
  items: SourceItemView[];
  onOpen?: (path: string) => void;
  openPath?: string | null;
}) {
  const missing = title === "Not loaded";
  return (
    <div className="px-4 py-3">
      <h4 className="text-xs font-semibold text-gray-500 uppercase tracking-wide mb-2">
        {title} <span className="font-normal normal-case">({items.length})</span>
      </h4>
      <table className="w-full table-fixed text-xs">
        <colgroup>
          <col className="w-28" />
          <col />
          <col className="w-20" />
          <col className="w-2/5" />
        </colgroup>
        <tbody>
          {items.map((item) => (
            <tr key={item.sourceId} className="border-t border-gray-100 align-top">
              <td className="py-1.5 pr-3 whitespace-nowrap text-gray-500">{kindLabel[item.kind]}</td>
              <td className="py-1.5 pr-3 text-gray-800 break-words">
                {item.path && onOpen ? (
                  <button
                    type="button"
                    onClick={() => onOpen(item.path!)}
                    className={cn("inline-flex items-center gap-1 text-left text-blue-700 hover:underline", openPath === item.path && "font-semibold")}
                  >
                    {IMAGE.test(item.path) ? <ImageIcon className="w-3 h-3" /> : <FileText className="w-3 h-3" />}
                    {item.title ?? item.path}
                  </button>
                ) : (
                  <span>{item.title ?? item.ref ?? item.sourceId}</span>
                )}
                {item.revision && <code className="ml-1.5 text-[11px] text-gray-500">{item.revision.slice(0, 12)}</code>}
              </td>
              <td className="py-1.5 pr-3 whitespace-nowrap text-gray-500">{size(item.sizeBytes)}</td>
              <td className="py-1.5 text-gray-600">
                {item.reason}
                {missing && item.problem && <span className="block text-red-700">{item.problem}</span>}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
