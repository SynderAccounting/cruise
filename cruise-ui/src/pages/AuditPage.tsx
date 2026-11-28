import { useEffect, useMemo, useState } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { Download, Loader2, Search } from "lucide-react";
import { apiClient } from "@/shared/api/client";
import { useAuth } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { personName } from "@/shared/people";
import { Skeleton } from "@/shared/ui/Skeleton";
import { cn } from "@/shared/ui/utils";
import { AuditFeed } from "@/features/audit/AuditFeed";
import type { AuditLogEntry } from "@/features/audit/AuditTable";
import { buildFeed, toCsv } from "@/features/audit/feed";
import { displayName } from "@/features/members/people";
import { useMembers } from "@/features/members/hooks";

interface AuditPageData {
  items: AuditLogEntry[];
  totalElements: number;
  totalPages: number;
  page: number;
}

type Period = "today" | "7d" | "30d" | "all";

const PERIODS: { value: Period; label: string }[] = [
  { value: "today", label: "Today" },
  { value: "7d", label: "Last 7 days" },
  { value: "30d", label: "Last 30 days" },
  { value: "all", label: "All time" },
];

const MODULES: { value: string; label: string }[] = [
  { value: "", label: "All modules" },
  { value: "delivery", label: "Delivery" },
  { value: "settings", label: "Settings" },
  { value: "members", label: "Members" },
  { value: "projects", label: "Projects" },
  { value: "organization", label: "Organization" },
  { value: "users", label: "Users" },
];

const PAGE_SIZE = 100;
/** The most rows a CSV export holds: the server's largest page of an organization's log. */
const EXPORT_SIZE = 5000;

/** The start of [period] on the reader's calendar: midnight today, or that many days back; null for all time. */
function periodStart(period: Period): string | null {
  if (period === "all") return null;
  const start = new Date();
  start.setHours(0, 0, 0, 0);
  start.setDate(start.getDate() - (period === "7d" ? 6 : period === "30d" ? 29 : 0));
  return start.toISOString();
}

/**
 * The organization's own audit (`/api/audit`) as a feed: by day, the repeats of one person on one task folded
 * into one line (`AuditFeed`). A manager reads everyone's rows and may pick a person; everyone else reads their own. A search
 * over who, the action and the details (a task's key among them), the module, the period, only the failures, and a CSV of
 * what the filters keep. The platform's log is `AdminAuditPage`, still a table.
 */
export function AuditPage() {
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const me = useAuth((s) => s.user?.email ?? null);
  const addToast = useToast((s) => s.add);
  const [typed, setTyped] = useState("");
  const [query, setQuery] = useState("");
  const [person, setPerson] = useState("");
  const [module, setModule] = useState("");
  const [period, setPeriod] = useState<Period>("7d");
  const [failures, setFailures] = useState(false);
  const [exporting, setExporting] = useState(false);

  // The search asks the server once the typing pauses, not at every key.
  useEffect(() => {
    const id = setTimeout(() => setQuery(typed.trim()), 300);
    return () => clearTimeout(id);
  }, [typed]);

  const from = periodStart(period);
  const params = (page: number, size: number) => {
    const p = new URLSearchParams({ page: String(page), size: String(size) });
    if (manager && person) p.set("username", person);
    if (module) p.set("module", module);
    if (failures) p.set("outcome", "FAILURE");
    if (from) p.set("from", from);
    if (query) p.set("q", query);
    return p;
  };

  const feed = useInfiniteQuery({
    queryKey: ["audit", "feed", { manager, person, module, failures, from, query }],
    queryFn: ({ pageParam }) => apiClient.get<AuditPageData>(`/api/audit?${params(pageParam, PAGE_SIZE)}`).then((r) => r.data),
    initialPageParam: 0,
    getNextPageParam: (last) => (last.page + 1 < last.totalPages ? last.page + 1 : undefined),
  });

  const { data: members } = useMembers(manager);
  const names = useMemo(() => new Map((members?.members ?? []).map((m) => [m.email.toLowerCase(), displayName(m)])), [members]);
  const nameOf = (email: string) => (me && email.toLowerCase() === me.toLowerCase() ? "You" : (names.get(email.toLowerCase()) ?? personName(email)));
  const people = useMemo(
    () => (members?.members ?? []).map((m) => ({ email: m.email, name: displayName(m) })).sort((a, b) => a.name.localeCompare(b.name)),
    [members],
  );

  const rows = useMemo(() => feed.data?.pages.flatMap((p) => p.items) ?? [], [feed.data]);
  const days = useMemo(() => buildFeed(rows), [rows]);
  const total = feed.data?.pages[0]?.totalElements ?? 0;
  const narrowed = person !== "" || module !== "" || failures || query !== "" || period !== "7d";

  const clear = () => {
    setTyped("");
    setQuery("");
    setPerson("");
    setModule("");
    setFailures(false);
    setPeriod("7d");
  };

  const exportCsv = async () => {
    setExporting(true);
    try {
      const data = await apiClient.get<AuditPageData>(`/api/audit?${params(0, EXPORT_SIZE)}`).then((r) => r.data);
      const link = document.createElement("a");
      const url = URL.createObjectURL(new Blob([toCsv(data.items)], { type: "text/csv;charset=utf-8" }));
      link.href = url;
      link.download = `audit-log-${new Date().toISOString().slice(0, 10)}.csv`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
      if (data.totalElements > data.items.length) {
        addToast({ type: "warning", title: "Audit log", message: `The CSV holds the newest ${data.items.length} of ${data.totalElements} events.` });
      }
    } catch {
      addToast({ type: "error", title: "Export failed", message: "Could not read the audit log for the CSV." });
    } finally {
      setExporting(false);
    }
  };

  const control = "h-[var(--ctrl-h)] rounded-lg border border-gray-300 bg-surface px-2.5 text-sm text-gray-800";

  return (
    <div className="mx-auto flex max-w-[1120px] flex-col gap-4">
      <div className="flex flex-wrap items-end justify-between gap-x-4 gap-y-1">
        <div>
          <h1 className="text-2xl font-bold text-gray-900">Audit log</h1>
          <p className="mt-1 text-sm text-gray-600">
            {manager ? "Who changed what in the organization" : "What you changed"}, newest first. Repeats by one person on one
            task within minutes fold into one line; a failure stands out in red.
          </p>
        </div>
        {feed.data && <p className="text-xs text-gray-500">{total.toLocaleString()} events</p>}
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <label className="relative min-w-0 flex-[1_1_260px]">
          <span className="sr-only">Search the audit log</span>
          <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-gray-500" aria-hidden="true" />
          <input
            type="search"
            className="input h-[var(--ctrl-h)] pl-9"
            placeholder="Search a task key, a person or what changed"
            value={typed}
            onChange={(e) => setTyped(e.target.value)}
          />
        </label>
        {manager && (
          <select aria-label="Person" className={control} value={person} onChange={(e) => setPerson(e.target.value)}>
            <option value="">Everyone</option>
            {people.map((p) => (
              <option key={p.email} value={p.email}>
                {p.name}
              </option>
            ))}
          </select>
        )}
        <select aria-label="Module" className={control} value={module} onChange={(e) => setModule(e.target.value)}>
          {MODULES.map((m) => (
            <option key={m.value} value={m.value}>
              {m.label}
            </option>
          ))}
        </select>
        <select aria-label="Period" className={control} value={period} onChange={(e) => setPeriod(e.target.value as Period)}>
          {PERIODS.map((p) => (
            <option key={p.value} value={p.value}>
              {p.label}
            </option>
          ))}
        </select>
        <button
          type="button"
          role="switch"
          aria-checked={failures}
          onClick={() => setFailures((v) => !v)}
          className="inline-flex h-[var(--ctrl-h)] items-center gap-2 rounded-lg px-1.5 text-sm text-gray-800"
        >
          <span className={cn("relative h-[18px] w-8 rounded-full transition-colors", failures ? "bg-red-600" : "bg-gray-400")} aria-hidden="true">
            <span className={cn("absolute top-0.5 h-3.5 w-3.5 rounded-full bg-white transition-all", failures ? "left-4" : "left-0.5")} />
          </span>
          Only failures
        </button>
        <button
          type="button"
          onClick={() => void exportCsv()}
          disabled={exporting || total === 0}
          className="ml-auto inline-flex h-[var(--ctrl-h)] items-center gap-1.5 rounded-lg px-2.5 text-sm font-medium text-blue-700 hover:bg-blue-50 disabled:text-gray-400 disabled:hover:bg-transparent"
        >
          {exporting ? <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" /> : <Download className="h-4 w-4" aria-hidden="true" />}
          Export CSV
        </button>
      </div>

      {feed.isLoading ? (
        <FeedSkeleton />
      ) : feed.isError ? (
        <p className="rounded-xl border border-red-200 bg-red-50 p-4 text-sm text-red-800">Could not load the audit log.</p>
      ) : days.length === 0 ? (
        <div className="flex flex-col items-center gap-2 rounded-xl border border-gray-200 bg-surface p-8 text-center text-sm text-gray-600">
          <p>{narrowed ? "Nothing matches these filters." : "Nothing happened in the last 7 days."}</p>
          {narrowed ? (
            <button type="button" onClick={clear} className="font-medium text-blue-700 hover:underline">
              Clear filters
            </button>
          ) : (
            <button type="button" onClick={() => setPeriod("all")} className="font-medium text-blue-700 hover:underline">
              Show all time
            </button>
          )}
        </div>
      ) : (
        <>
          <AuditFeed days={days} partialLast={!!feed.hasNextPage} nameOf={nameOf} />
          {feed.hasNextPage && (
            <button
              type="button"
              onClick={() => void feed.fetchNextPage()}
              disabled={feed.isFetchingNextPage}
              className="inline-flex h-10 items-center justify-center gap-2 self-center rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-800 hover:bg-gray-50 disabled:opacity-60"
            >
              {feed.isFetchingNextPage && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
              Show older events
            </button>
          )}
        </>
      )}
    </div>
  );
}

function FeedSkeleton() {
  return (
    <div aria-hidden="true" className="flex flex-col gap-2">
      <Skeleton className="h-4 w-48" />
      <div className="rounded-xl border border-gray-200 bg-surface">
        {Array.from({ length: 6 }).map((_, i) => (
          <div key={i} className="flex gap-3 border-t border-gray-100 px-4 py-3 first:border-t-0">
            <Skeleton className="h-4 w-12" />
            <div className="flex flex-1 flex-col gap-2">
              <Skeleton className="h-4 w-1/3" />
              <Skeleton className="h-3 w-2/3" />
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}
