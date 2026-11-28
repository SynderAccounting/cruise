import { useQuery } from "@tanstack/react-query";
import { apiClient } from "@/shared/api/client";
import type { AuditLogEntry } from "@/features/audit/AuditTable";

/** The unfinished tasks' counts and the ones a person has to act on (`GET /api/dashboard/now`). */
export interface DashboardNow {
  running: number;
  /** Waiting for a person and not failed: an approval, people testing, a GitHub issue gone. */
  waitingForPerson: number;
  queued: number;
  failed: number;
  notStarted: number;
  /** Every task that needs a person — the failed ones too —, the longest-waiting first. */
  waiting: WaitingTask[];
}

export interface WaitingTask {
  id: string;
  issueKey: string;
  summary: string | null;
  phase: string;
  phaseStatus: string;
  /** Since when it waits: its phase finished or failed then. */
  since: string | null;
  /** Why, when it is not the phase status — its GitHub issue went away. */
  reason: string | null;
  mine: boolean;
}

/** Whether each connection works (`GET /api/dashboard/connections`), checked at most a minute before. */
export interface DashboardConnections {
  integrations: Record<string, string>;
  integrationProblems: Record<string, string>;
  checkedAt: string;
}

/** A period's tasks by month or by week (`GET /api/dashboard/over-time`). Dates are `YYYY-MM-DD`, UTC, both ends included. */
export interface DashboardOverTime {
  from: string;
  to: string;
  unit: "MONTH" | "WEEK";
  buckets: OverTimeBucket[];
  started: number;
  done: number;
  avgHours: number | null;
  insideHours: number | null;
  betweenHours: number | null;
  longestPhases: { phase: string; avgHours: number }[];
}

export interface OverTimeBucket {
  from: string;
  to: string;
  started: number;
  done: number;
  avgHours: number | null;
  /** The period cuts it, or it is still going. */
  partial: boolean;
}

/** The first part to show: no outside service is asked for it. */
export function useDashboardNow(mineName: string | null) {
  return useQuery({
    queryKey: ["dashboard", "now", mineName],
    queryFn: () =>
      apiClient.get<DashboardNow>("/api/dashboard/now", { params: mineName ? { mineName } : {} }).then((r) => r.data),
  });
}

/** The slow part — every connection is asked — so it loads on its own and holds nothing else up. */
export function useDashboardConnections() {
  return useQuery({
    queryKey: ["dashboard", "connections"],
    queryFn: () => apiClient.get<DashboardConnections>("/api/dashboard/connections").then((r) => r.data),
    staleTime: 60_000,
  });
}

export function useDashboardOverTime(from: string, to: string) {
  return useQuery({
    queryKey: ["dashboard", "over-time", from, to],
    queryFn: () => apiClient.get<DashboardOverTime>("/api/dashboard/over-time", { params: { from, to } }).then((r) => r.data),
    // A new period keeps the old numbers in place, dimmed, until its own arrive.
    placeholderData: (previous) => previous,
  });
}

/** One page of the audit log, newest first. */
export interface AuditPage {
  items: AuditLogEntry[];
  totalElements: number;
}

/** How many of today's audit rows the Today card reads — a busy day has a few hundred. */
const TODAY_ROWS = 500;

/** Today's audit log from the reader's midnight: everyone's for a manager, one's own for anybody else (the server decides). */
export function useTodayActivity() {
  const midnight = new Date();
  midnight.setHours(0, 0, 0, 0);
  const from = midnight.toISOString();
  return useQuery({
    queryKey: ["dashboard", "today", from],
    queryFn: () =>
      apiClient.get<AuditPage>("/api/audit", { params: { from, page: 0, size: TODAY_ROWS } }).then((r) => r.data),
  });
}
