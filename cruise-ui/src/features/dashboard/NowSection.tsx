import { useState } from "react";
import { Link } from "react-router-dom";
import { AlertTriangle, Check, ChevronDown, Loader2 } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { Skeleton } from "@/shared/ui/Skeleton";
import { pipelineFilterHref, type PipelineFilterState } from "@/features/delivery/pipelineFilter";
import { phaseLabel } from "@/features/delivery/phaseLabels";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { taskPath, useProjectKey } from "@/shared/routes";
import { useShellMode } from "@/shared/hooks/useShellMode";
import type { DashboardConnections, DashboardNow, WaitingTask } from "./api";
import { SectionError } from "./SectionError";

const HOUR_MS = 3_600_000;
const DAY_MS = 24 * HOUR_MS;

/** How long ago [since] was, short: `16d`, `5h`, `12m`. */
function age(since: string | null, now: number): string {
  if (!since) return "";
  const ms = Math.max(0, now - Date.parse(since));
  if (ms >= DAY_MS) return `${Math.floor(ms / DAY_MS)}d`;
  if (ms >= HOUR_MS) return `${Math.floor(ms / HOUR_MS)}h`;
  return `${Math.max(1, Math.floor(ms / 60_000))}m`;
}

/** The same in words, for a sentence: `16 days`, `5 hours`, `12 minutes`. */
function ageWords(since: string | null, now: number): string {
  if (!since) return "";
  const ms = Math.max(0, now - Date.parse(since));
  const [n, unit] = ms >= DAY_MS ? [Math.floor(ms / DAY_MS), "day"] : ms >= HOUR_MS ? [Math.floor(ms / HOUR_MS), "hour"] : [Math.max(1, Math.floor(ms / 60_000)), "minute"];
  return `${n} ${unit}${n === 1 ? "" : "s"}`;
}

/** A wait of a week or more reads red, of three days amber. */
function ageTone(since: string | null, now: number): string {
  const ms = since ? now - Date.parse(since) : 0;
  if (ms >= 7 * DAY_MS) return "text-red-700";
  if (ms >= 3 * DAY_MS) return "text-amber-700";
  return "text-gray-500";
}

/** What the person is asked to do, the chip's tone and the button's word. */
function ask(task: WaitingTask): { what: string; tone: string; action: string } {
  const phase = phaseLabel(task.phase);
  if (task.phaseStatus === "FAILED") return { what: `${phase} failed — look at its log and start it again`, tone: "bg-red-100 text-red-800", action: "Open" };
  if (task.reason) return { what: task.reason, tone: "bg-amber-100 text-amber-800", action: "Open" };
  if (task.phase === "TESTING") return { what: "Testing with people", tone: "bg-blue-100 text-blue-800", action: "Open" };
  return { what: `Approve the ${phase.toLowerCase()}`, tone: "bg-amber-100 text-amber-800", action: "Review & approve" };
}

/**
 * The Dashboard's "now": one sentence of what waits and fails, the connections beside it, the counts — each opens its tasks in
 * Delivery — and the tasks a person has to act on, the longest-waiting first.
 */
export function NowSection({
  now,
  error,
  onRetry,
  connections,
  mineCaption,
}: {
  now: DashboardNow | undefined;
  error: unknown;
  onRetry: () => void;
  connections: { data: DashboardConnections | undefined; error: unknown; onRetry: () => void };
  /** Whose "Mine" is — the toggle's tooltip. */
  mineCaption: string;
}) {
  if (error && !now) return <SectionError what="what waits for a person" error={error} onRetry={onRetry} />;
  if (!now) return <NowSkeleton />;
  return (
    <>
      <StatusStrip now={now} connections={connections} />
      <Counters now={now} />
      <WaitingList now={now} mineCaption={mineCaption} />
    </>
  );
}

function NowSkeleton() {
  return (
    <div className="flex flex-col gap-4" aria-busy="true" aria-label="Loading what waits for a person">
      <Skeleton className="h-[54px] w-full rounded-xl" />
      <div className="flex gap-2">
        {Array.from({ length: 5 }).map((_, i) => (
          <Skeleton key={i} className="h-10 w-32 rounded-[10px]" />
        ))}
      </div>
      <Skeleton className="h-56 w-full rounded-xl" />
    </div>
  );
}

function sentence(now: DashboardNow, at: number) {
  const waiting = now.waiting.filter((t) => t.phaseStatus !== "FAILED");
  const oldest = waiting[0];
  const { running, failed } = now;
  const second =
    running === 0 && failed === 0
      ? "Nothing is running or failing."
      : failed === 0
        ? `${running} running, nothing failing.`
        : running === 0
          ? `${failed} failed, nothing running.`
          : `${running} running, ${failed} failed.`;
  if (waiting.length === 0) return `Nothing waits for a person. ${second}`;
  return (
    <>
      {waiting.length} {waiting.length === 1 ? "task waits" : "tasks wait"} for a person — {waiting.length === 1 ? "" : "the oldest, "}
      <span className="whitespace-nowrap">{oldest.issueKey}</span>, for {ageWords(oldest.since, at)}. {second}
    </>
  );
}

/** How the connections are named for people; one not listed here is shown as the server names it. */
const CONNECTION_NAMES: Record<string, string> = {
  github: "GitHub",
  jira: "Jira",
  circleci: "CircleCI",
  slack: "Slack",
  "test-server": "Test Server",
  figma: "Figma",
  files: "Files",
  confluence: "Confluence",
  "data-api": "Data API",
  cloudwatch: "CloudWatch",
};

const connectionName = (name: string) => CONNECTION_NAMES[name] ?? name;

function StatusStrip({ now, connections }: { now: DashboardNow; connections: { data: DashboardConnections | undefined; error: unknown; onRetry: () => void } }) {
  const phone = useShellMode() === "phone";
  const [at] = useState(() => Date.now());
  const tone = now.failed > 0 ? "border-red-200 bg-red-50" : now.waitingForPerson > 0 ? "border-amber-200 bg-amber-50" : "border-gray-200 bg-surface";
  return (
    <div className={cn("flex flex-wrap items-center gap-x-4 gap-y-2.5 rounded-xl border px-4 py-3.5", tone)}>
      <h2 className={cn("min-w-0 flex-[1_1_360px] font-semibold text-gray-900", phone ? "text-[15px] leading-[22px]" : "text-[17px] leading-6")}>{sentence(now, at)}</h2>
      <ConnectionsStatus {...connections} />
    </div>
  );
}

/**
 * The connections in one line — all up, which are down, or still being checked — that opens the full list with why one is
 * down. Loaded on its own: checking means asking every outside service.
 */
function ConnectionsStatus({ data, error, onRetry }: { data: DashboardConnections | undefined; error: unknown; onRetry: () => void }) {
  const [open, setOpen] = useState(false);
  if (!data) {
    if (error) {
      return (
        <span className="inline-flex items-center gap-2 text-[13px] text-gray-600">
          The connections could not be checked.
          <button type="button" onClick={onRetry} className="font-medium text-blue-700 hover:underline">
            Try again
          </button>
        </span>
      );
    }
    return (
      <span className="inline-flex items-center gap-1.5 text-[13px] text-gray-500" role="status">
        <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" /> Checking connections…
      </span>
    );
  }
  const entries = Object.entries(data.integrations);
  const down = entries.filter(([, status]) => status !== "UP").map(([name]) => name);
  return (
    <>
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        className={cn(
          "inline-flex min-h-9 items-center gap-1.5 rounded-lg px-1.5 text-[13px] font-semibold hover:bg-black/5 dark:hover:bg-white/5",
          down.length > 0 ? "text-red-700" : "text-green-700",
        )}
      >
        {down.length > 0 ? <AlertTriangle className="h-4 w-4" aria-hidden="true" /> : <Check className="h-4 w-4" strokeWidth={2.5} aria-hidden="true" />}
        {down.length === 0 ? `All ${entries.length} connections up` : `${down.length} down: ${down.map(connectionName).join(", ")}`}
        <ChevronDown className={cn("h-3.5 w-3.5 text-gray-400 transition-transform", open && "rotate-180")} aria-hidden="true" />
      </button>
      {open && (
        <ul className="grid basis-full grid-cols-1 gap-x-6 gap-y-1.5 border-t border-black/5 pt-2.5 text-sm text-gray-700 tablet:grid-cols-2 desktop:grid-cols-3 dark:border-white/10">
          {entries.map(([name, status]) => (
            <li key={name} className={cn("min-w-0", status !== "UP" && "tablet:col-span-2 desktop:col-span-3")}>
              <span className="flex items-center gap-1.5">
                <span className={cn("h-2 w-2 shrink-0 rounded-full", status === "UP" ? "bg-green-500" : "bg-red-500")} aria-hidden="true" />
                {connectionName(name)}
                {status !== "UP" && <span className="text-red-700"> — down</span>}
              </span>
              {status !== "UP" && (
                <span className="mt-0.5 block pl-3.5 text-[13px] text-gray-600">
                  {data.integrationProblems[name] ?? "Its check failed and gave no reason. A manager can look at it in Organization settings → Connections."}
                </span>
              )}
            </li>
          ))}
        </ul>
      )}
    </>
  );
}

function Counters({ now }: { now: DashboardNow }) {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  const counters: { label: string; value: number; filter: Partial<PipelineFilterState>; hot?: string }[] = [
    { label: "Waiting for a person", value: now.waitingForPerson, filter: { pipelineStatus: ["WAITING_APPROVAL"] }, hot: "border-amber-200 bg-amber-50 [&>b]:text-amber-800" },
    { label: "Running", value: now.running, filter: { pipelineStatus: ["RUNNING"] } },
    { label: "Queued", value: now.queued, filter: { queuedOnly: true } },
    { label: "Failed", value: now.failed, filter: { pipelineStatus: ["FAILED"] }, hot: "border-red-200 bg-red-50 [&>b]:text-red-800" },
    { label: "Not started", value: now.notStarted, filter: { pipelineStatus: ["PENDING"] } },
  ];
  return (
    // One row that scrolls sideways on a phone rather than wrapping into a block of five.
    <nav aria-label="Tasks by state" className="-mx-4 flex gap-2 overflow-x-auto px-4 pb-0.5 tablet:mx-0 tablet:flex-wrap tablet:overflow-visible tablet:px-0">
      {counters.map((c) => (
        <Link
          key={c.label}
          to={pipelineFilterHref(orgSlug, projectKey, c.filter)}
          className={cn(
            "flex shrink-0 items-baseline gap-1.5 rounded-[10px] border border-gray-200 bg-surface px-3 py-2 hover:border-gray-300",
            c.value > 0 && c.hot,
            c.value === 0 && "[&>b]:text-gray-400",
          )}
        >
          <b className="text-lg tabular-nums text-gray-900">{c.value}</b>
          <span className="whitespace-nowrap text-[13px] text-gray-600">{c.label}</span>
        </Link>
      ))}
    </nav>
  );
}

function WaitingList({ now, mineCaption }: { now: DashboardNow; mineCaption: string }) {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  const phone = useShellMode() === "phone";
  const [mine, setMine] = useState(false);
  const [at] = useState(() => Date.now());
  const tasks = mine ? now.waiting.filter((t) => t.mine) : now.waiting;
  return (
    <section aria-labelledby="dash-waiting" className="overflow-hidden rounded-xl border border-gray-200 bg-surface">
      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-2 border-b border-gray-100 px-4 py-3.5">
        <h2 id="dash-waiting" className="text-[15px] font-semibold leading-[22px] text-gray-900">
          Waiting for a person <span className="font-normal text-gray-500">· {tasks.length}</span>
        </h2>
        <div role="group" aria-label="Whose" className="inline-flex gap-0.5 rounded-[9px] bg-gray-100 p-[3px]">
          {[
            { value: false, label: "Everyone", title: undefined },
            { value: true, label: "Mine", title: mineCaption },
          ].map((o) => (
            <button
              key={o.label}
              type="button"
              title={o.title}
              aria-pressed={mine === o.value}
              onClick={() => setMine(o.value)}
              className={cn(
                "h-[30px] rounded-[7px] px-3 text-[13px]",
                mine === o.value ? "bg-surface font-semibold text-gray-900 shadow-[0_0_0_1px_var(--color-control-border)]" : "font-medium text-gray-600 hover:text-gray-900",
              )}
            >
              {o.label}
            </button>
          ))}
        </div>
      </div>
      {tasks.length === 0 ? (
        <p className="flex items-center gap-2 px-4 py-4 text-sm text-gray-500">
          <Check className="h-4 w-4 text-green-600" aria-hidden="true" />
          {mine ? "Nothing of yours waits for a person." : "Nothing waits for a person."}
        </p>
      ) : (
        <ul>
          {tasks.map((task) => {
            const { what, tone, action } = ask(task);
            const href = taskPath(orgSlug, projectKey, task.issueKey);
            const title = (
              <>
                <span className="font-semibold text-blue-700">{task.issueKey}</span>
                {task.summary && <span className="text-gray-900"> · {task.summary}</span>}
              </>
            );
            if (phone) {
              return (
                <li key={task.id} className="border-t border-gray-100 first:border-t-0">
                  <Link to={href} className="flex flex-col gap-1 px-4 py-3 hover:bg-gray-50">
                    <span className="line-clamp-2 text-sm font-semibold">{title}</span>
                    <span className="flex flex-wrap items-center gap-x-2 gap-y-1 text-[13px] text-gray-600">
                      <span className={cn("rounded-md px-2 text-xs font-semibold leading-5", tone)}>{phaseLabel(task.phase)}</span>
                      <span className="min-w-0">{what}</span>
                      {task.since && <span className={cn("text-xs font-semibold", ageTone(task.since, at))}>· waiting {age(task.since, at)}</span>}
                    </span>
                  </Link>
                </li>
              );
            }
            return (
              <li key={task.id} className="flex items-center gap-x-3.5 border-t border-gray-100 px-4 py-3 first:border-t-0">
                <span className={cn("w-12 shrink-0 text-xs font-semibold tabular-nums", ageTone(task.since, at))} title={task.since ? `Waiting since ${new Date(task.since).toLocaleString()}` : undefined}>
                  {age(task.since, at)}
                </span>
                <div className="min-w-0 flex-1">
                  <Link to={href} className="block truncate text-sm font-semibold hover:underline" title={task.summary ?? undefined}>
                    {title}
                  </Link>
                  <p className={cn("mt-0.5 truncate text-[13px]", task.phaseStatus === "FAILED" ? "text-red-700" : "text-gray-600")} title={what}>
                    {what}
                  </p>
                </div>
                <span className={cn("hidden shrink-0 rounded-md px-2 text-xs font-semibold leading-5 tablet:inline", tone)}>{phaseLabel(task.phase)}</span>
                <Link
                  to={href}
                  aria-label={`${action}: ${task.issueKey}`}
                  className="inline-flex h-[var(--ctrl-h)] shrink-0 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-[13px] font-semibold text-gray-700 hover:bg-gray-50"
                >
                  {action}
                </Link>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
