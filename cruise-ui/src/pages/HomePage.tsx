import { useMemo } from "react";
import { useSearchParams } from "react-router-dom";
import { useAuth } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { personName } from "@/shared/people";
import { cn } from "@/shared/ui/utils";
import { ClaudePauseBanner } from "@/features/delivery/ClaudePauseBanner";
import { useMembers } from "@/features/members/hooks";
import { displayName } from "@/features/members/people";
import { useDashboardConnections, useDashboardNow, useTodayActivity } from "@/features/dashboard/api";
import { NowSection } from "@/features/dashboard/NowSection";
import { TodayCard } from "@/features/dashboard/TodayCard";
import { OverTime } from "@/features/dashboard/OverTime";
import { periodFromParams, periodToParams, type Period } from "@/features/dashboard/period";

/**
 * The Dashboard: what needs someone now, and how the work went over a period. Each part asks for its own data and shows as
 * soon as it has it — the tasks that wait first, the connections (every outside service is asked) whenever they answer.
 */
export function HomePage() {
  const phone = useShellMode() === "phone";
  const user = useAuth((s) => s.user);
  const isManager = useAuth((s) => s.hasRole("MANAGER"));
  const [params, setParams] = useSearchParams();
  const period = periodFromParams(params);
  const setPeriod = (next: Period) => setParams(periodToParams(next, params), { replace: true });

  // Jira names an assignee by display name, the portal knows an email: "Mine" is matched on both, as in Delivery.
  const myName = [user?.firstName, user?.lastName].filter(Boolean).join(" ").trim() || null;
  const now = useDashboardNow(myName);
  const connections = useDashboardConnections();
  const today = useTodayActivity();

  const { data: members } = useMembers(isManager);
  const names = useMemo(() => new Map((members?.members ?? []).map((m) => [m.email.toLowerCase(), displayName(m)])), [members]);
  const me = user?.email?.toLowerCase();
  const nameOf = (email: string) => (email.toLowerCase() === me ? "You" : (names.get(email.toLowerCase()) ?? personName(email)));

  return (
    <div className={cn("mx-auto flex max-w-[1120px] flex-col", phone ? "gap-3.5" : "gap-5")}>
      <ClaudePauseBanner />
      <div>
        <h1 className={cn("font-bold tracking-[-0.02em] text-gray-900", phone ? "text-[22px] leading-7" : "text-2xl leading-[30px]")}>Dashboard</h1>
        {!phone && <p className="mt-1 text-sm text-gray-600">What needs someone now, and how the work went over the period you pick.</p>}
      </div>
      <NowSection
        now={now.data}
        error={now.error}
        onRetry={() => void now.refetch()}
        connections={{ data: connections.data, error: connections.error, onRetry: () => void connections.refetch() }}
        mineCaption="Assigned to you, started by you or run under your name"
      />
      <TodayCard page={today.data} error={today.error} onRetry={() => void today.refetch()} isManager={isManager} nameOf={nameOf} />
      <OverTime period={period} onPeriod={setPeriod} />
    </div>
  );
}
