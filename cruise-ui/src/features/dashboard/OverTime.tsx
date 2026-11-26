import { useEffect, useRef, useState } from "react";
import { Link } from "react-router-dom";
import { CalendarDays, ChevronDown } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { Skeleton } from "@/shared/ui/Skeleton";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { pipelineFilterHref } from "@/features/delivery/pipelineFilter";
import { phaseLabel } from "@/features/delivery/phaseLabels";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { useProjectKey } from "@/shared/routes";
import { useDashboardOverTime, type DashboardOverTime, type OverTimeBucket } from "./api";
import { bucketNames, completedValue, countedBy, duration, PRESETS, presetPeriod, quickRanges, rangeText, todayIso, type BucketNames, type Period } from "./period";
import { RangePicker } from "./RangePicker";
import { SectionError } from "./SectionError";

/** The chart's height in px, its gridlines' gutter on the left. */
const PLOT_HEIGHT = 200;

/**
 * "Over time": everything under this line is counted for the period picked here — the tasks started and done in it, by month
 * (by week for two months or less), and where their time went. Everything above it is as of now.
 */
export function OverTime({ period, onPeriod }: { period: Period; onPeriod: (period: Period) => void }) {
  const phone = useShellMode() === "phone";
  const query = useDashboardOverTime(period.from, period.to);
  const data = query.data;
  return (
    <>
      <div className="relative mt-2 flex flex-wrap items-end justify-between gap-x-4 gap-y-2.5 border-t border-gray-200 pt-6">
        <div className="min-w-0">
          <h2 className="text-[17px] font-semibold leading-6 text-gray-900">Over time</h2>
          <p className="mt-0.5 text-[13px] text-gray-600">
            Counted for <b className="font-semibold text-gray-900">{rangeText(period.from, period.to)}</b>. Everything above this line is as of now.
          </p>
        </div>
        {phone ? <PeriodSheetButton period={period} onPeriod={onPeriod} /> : <PeriodSegments period={period} onPeriod={onPeriod} />}
      </div>
      {query.error && !data ? (
        <SectionError what="the period's numbers" error={query.error} onRetry={() => void query.refetch()} />
      ) : !data ? (
        <div className="flex flex-col gap-4" aria-busy="true" aria-label="Loading the period's numbers">
          <Skeleton className="h-[340px] w-full rounded-xl" />
          <Skeleton className="h-36 w-full rounded-xl" />
        </div>
      ) : (
        // A new period keeps the old numbers, dimmed, until its own arrive.
        <div className={cn("flex flex-col gap-5 transition-opacity", query.isPlaceholderData && "opacity-50")} aria-busy={query.isPlaceholderData}>
          <TasksCard data={data} />
          <TimeCard data={data} />
        </div>
      )}
    </>
  );
}

function PeriodSegments({ period, onPeriod }: { period: Period; onPeriod: (period: Period) => void }) {
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const today = todayIso();

  // Closed by a click anywhere else and by Esc, which hands the focus back to Custom.
  useEffect(() => {
    if (!open) return;
    const outside = (e: MouseEvent) => {
      if (box.current && !box.current.contains(e.target as Node) && !trigger.current?.contains(e.target as Node)) setOpen(false);
    };
    const escape = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setOpen(false);
        trigger.current?.focus();
      }
    };
    document.addEventListener("mousedown", outside);
    document.addEventListener("keydown", escape);
    return () => {
      document.removeEventListener("mousedown", outside);
      document.removeEventListener("keydown", escape);
    };
  }, [open]);

  const segment = (on: boolean) =>
    cn("h-[30px] whitespace-nowrap rounded-[7px] px-3 text-[13px]", on ? "bg-surface font-semibold text-gray-900 shadow-[0_0_0_1px_var(--color-control-border)]" : "font-medium text-gray-600 hover:text-gray-900");
  return (
    <>
      <div role="group" aria-label="Period" className="inline-flex max-w-full flex-wrap gap-0.5 rounded-[9px] bg-gray-100 p-[3px]">
        {PRESETS.map((p) => (
          <button key={p.key} type="button" aria-pressed={period.key === p.key} onClick={() => onPeriod(presetPeriod(p.key, today))} className={segment(period.key === p.key)}>
            {p.label}
          </button>
        ))}
        <button
          ref={trigger}
          type="button"
          aria-pressed={period.key === "custom"}
          aria-expanded={open}
          aria-haspopup="dialog"
          onClick={() => setOpen((v) => !v)}
          className={cn(segment(period.key === "custom"), "inline-flex items-center gap-1.5")}
        >
          <CalendarDays className="h-[15px] w-[15px]" aria-hidden="true" />
          {period.key === "custom" ? rangeText(period.from, period.to) : "Custom"}
          <ChevronDown className="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>
      {open && (
        <div ref={box} className="absolute right-0 top-[calc(100%+8px)] z-20 max-w-full">
          <RangePicker
            from={period.from}
            to={period.to}
            today={today}
            onCancel={() => {
              setOpen(false);
              trigger.current?.focus();
            }}
            onApply={(from, to) => {
              setOpen(false);
              onPeriod({ key: "custom", from, to });
              trigger.current?.focus();
            }}
          />
        </div>
      )}
    </>
  );
}

/** On a phone: one button with the period that opens a sheet — the quick periods, or a custom one by its two dates. */
function PeriodSheetButton({ period, onPeriod }: { period: Period; onPeriod: (period: Period) => void }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        type="button"
        aria-haspopup="dialog"
        aria-expanded={open}
        onClick={() => setOpen(true)}
        className="flex h-11 w-full items-center gap-2.5 rounded-[10px] border border-gray-300 bg-surface px-3 text-sm font-semibold text-gray-900"
      >
        <CalendarDays className="h-[18px] w-[18px] text-gray-600" aria-hidden="true" />
        <span className="flex-1 text-left">{rangeText(period.from, period.to)}</span>
        <ChevronDown className="h-4 w-4 text-gray-500" aria-hidden="true" />
      </button>
      {open && <PeriodSheet period={period} onClose={() => setOpen(false)} onPeriod={onPeriod} />}
    </>
  );
}

function PeriodSheet({ period, onClose, onPeriod }: { period: Period; onClose: () => void; onPeriod: (period: Period) => void }) {
  const today = todayIso();
  const [key, setKey] = useState(period.key);
  const [from, setFrom] = useState(period.from);
  const [to, setTo] = useState(period.to);
  const valid = key !== "custom" || (from !== "" && to !== "" && from <= to && to <= today);
  const options: { key: Period["key"]; label: string }[] = [
    { key: "m1", label: "This month" },
    { key: "m3", label: "3 months" },
    { key: "m6", label: "6 months" },
    { key: "y1", label: "Year" },
    { key: "custom", label: "Custom range" },
  ];
  const apply = () => {
    onPeriod(key === "custom" ? { key, from, to } : presetPeriod(key, today));
    onClose();
  };
  const dateField = "flex h-14 flex-col justify-center gap-0.5 rounded-[10px] border border-[var(--color-control-border)] bg-surface px-3 text-xs text-gray-600";
  return (
    <ResponsiveDialog
      title="Period"
      onClose={onClose}
      footer={
        <DialogActions>
          <button type="button" onClick={onClose} className="rounded-lg border border-gray-300 bg-surface text-sm font-semibold text-gray-700">
            Cancel
          </button>
          <button type="button" disabled={!valid} onClick={apply} className="rounded-lg bg-blue-600 text-sm font-semibold text-white disabled:opacity-45">
            Apply
          </button>
        </DialogActions>
      }
    >
      <fieldset>
        <legend className="sr-only">Period</legend>
        {options.map((o) => (
          <label key={o.key} className={cn("flex min-h-12 items-center gap-3 border-b border-gray-100 text-[15px] text-gray-900", key === o.key && "font-semibold")}>
            <input type="radio" name="dash-period" checked={key === o.key} onChange={() => setKey(o.key)} className="h-5 w-5 accent-blue-600" />
            {o.label}
          </label>
        ))}
      </fieldset>
      {key === "custom" && (
        <div className="flex flex-col gap-3">
          <div className="grid grid-cols-2 gap-2.5">
            <label className={dateField}>
              From
              <input type="date" value={from} max={to || today} onChange={(e) => setFrom(e.target.value)} className="bg-transparent text-[15px] font-semibold text-gray-900" />
            </label>
            <label className={dateField}>
              To
              <input type="date" value={to} min={from} max={today} onChange={(e) => setTo(e.target.value)} className="bg-transparent text-[15px] font-semibold text-gray-900" />
            </label>
          </div>
          <div role="group" aria-label="Quick ranges" className="flex flex-wrap gap-2">
            {quickRanges(today).map((r) => {
              const on = from === r.from && to === r.to;
              return (
                <button
                  key={r.label}
                  type="button"
                  aria-pressed={on}
                  onClick={() => {
                    setFrom(r.from);
                    setTo(r.to);
                  }}
                  className={cn("h-11 rounded-full border px-3.5 text-[13px]", on ? "border-blue-600 bg-blue-50 font-semibold text-blue-800" : "border-gray-300 bg-surface font-medium text-gray-700")}
                >
                  {r.label}
                </button>
              );
            })}
          </div>
          <p className="text-xs text-gray-500" aria-live="polite">
            {valid ? countedBy(from, to) : "Pick a first day no later than the last, and a last day no later than today."}
          </p>
        </div>
      )}
    </ResponsiveDialog>
  );
}

interface NamedBucket extends OverTimeBucket {
  names: BucketNames;
  href: string;
}

function TasksCard({ data }: { data: DashboardOverTime }) {
  const projectKey = useProjectKey();
  const orgSlug = useOrgSlug();
  const phone = useShellMode() === "phone";
  const today = todayIso();
  const weekly = data.unit === "WEEK";
  const buckets: NamedBucket[] = data.buckets.map((b, i) => ({
    ...b,
    names: bucketNames(b, data.unit, i > 0 ? data.buckets[i - 1] : null, today),
    href: pipelineFilterHref(orgSlug, projectKey, { completed: completedValue(b.from, b.to) }),
  }));
  return (
    <section aria-labelledby="dash-tasks" className="overflow-visible rounded-xl border border-gray-200 bg-surface">
      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 border-b border-gray-100 px-4 py-3.5">
        <h2 id="dash-tasks" className="text-[15px] font-semibold leading-[22px] text-gray-900">
          {weekly ? "Tasks by week" : "Tasks by month"}{" "}
          <span className="font-normal text-gray-500">
            · {data.done} done, {data.started} started
          </span>
        </h2>
        {data.done > 0 && (
          <Link to={pipelineFilterHref(orgSlug, projectKey, { completed: completedValue(data.from, data.to) })} className="text-[13px] font-medium text-blue-700 hover:underline">
            Open them in Delivery
          </Link>
        )}
      </div>
      {phone ? (
        <BucketRows buckets={buckets} weekly={weekly} />
      ) : (
        <div className="flex flex-wrap gap-x-8 gap-y-6 p-4">
          <Chart buckets={buckets} weekly={weekly} />
          <BucketTable data={data} buckets={buckets} weekly={weekly} />
        </div>
      )}
    </section>
  );
}

/** Gridline steps that read as round numbers, and the top of the scale. */
function scale(max: number): { step: number; top: number } {
  const step = max <= 5 ? 1 : max <= 10 ? 2 : max <= 25 ? 5 : max <= 50 ? 10 : 25;
  return { step, top: Math.max(step, Math.ceil(max / step) * step) };
}

function Chart({ buckets, weekly }: { buckets: NamedBucket[]; weekly: boolean }) {
  const [hover, setHover] = useState(-1);
  const max = Math.max(0, ...buckets.map((b) => b.done));
  const { step, top } = scale(max);
  const maxIndex = buckets.findIndex((b) => b.done === max);
  const last = buckets.length - 1;
  const ticks = Array.from({ length: top / step + 1 }, (_, i) => i * step);
  return (
    <div className="flex min-w-0 flex-[3_1_440px] flex-col">
      <div className="relative ml-7 mt-7" style={{ height: PLOT_HEIGHT }} role="group" aria-label={`Tasks done by ${weekly ? "week" : "month"}`}>
        {ticks.map((v) => (
          <div key={v} className="absolute inset-x-0 h-0 border-t border-gray-100" style={{ bottom: (v / top) * PLOT_HEIGHT }}>
            <span className="absolute -left-7 -top-2 w-5 text-right text-[11px] leading-4 tabular-nums text-gray-500">{v}</span>
          </div>
        ))}
        <div className="absolute inset-0 flex">
          {buckets.map((b, i) => {
            const height = Math.round((b.done / top) * PLOT_HEIGHT);
            const showValue = b.done > 0 && (buckets.length <= 8 || i === maxIndex || i === last || b.partial);
            if (b.done === 0) return <span key={b.from} className="min-w-0 flex-1" />;
            const align = buckets.length === 1 ? "left-1/2 -translate-x-1/2" : i === 0 ? "left-1" : i === last ? "right-1" : "left-1/2 -translate-x-1/2";
            return (
              <Link
                key={b.from}
                to={b.href}
                aria-label={`${b.names.long}: ${b.done} done, ${b.started} started. Open them in Delivery`}
                onMouseEnter={() => setHover(i)}
                onMouseLeave={() => setHover(-1)}
                onFocus={() => setHover(i)}
                onBlur={() => setHover(-1)}
                className="group relative flex min-w-0 flex-1 flex-col items-center justify-end rounded-t-md outline-none hover:bg-gray-50 focus-visible:ring-2 focus-visible:ring-blue-500"
              >
                {showValue && <span className="mb-1 text-xs font-semibold leading-4 tabular-nums text-gray-700">{b.done}</span>}
                <i className={cn("block w-6 max-w-[72%] rounded-t", b.partial ? "bg-blue-300" : "bg-blue-600 group-hover:bg-blue-700")} style={{ height }} />
                {hover === i && (
                  <span
                    role="tooltip"
                    className={cn("pointer-events-none absolute z-10 flex w-max max-w-[230px] flex-col gap-px rounded-lg bg-[#18181b] px-2.5 py-2 text-left text-xs leading-[17px] text-[#d4d4d8] shadow-lg", align)}
                    style={{ bottom: height + (showValue ? 30 : 10) }}
                  >
                    <b className="text-sm leading-5 text-white">{b.done} done</b>
                    <span>{b.names.long}</span>
                    <span>
                      {b.started} started · avg {duration(b.avgHours, true)} end-to-end
                    </span>
                    <em className="not-italic text-[#a1a1aa]">Click to open them</em>
                  </span>
                )}
              </Link>
            );
          })}
        </div>
      </div>
      <div className="ml-7 flex border-t border-gray-300" aria-hidden="true">
        {buckets.map((b) => (
          <span key={b.from} className="min-w-0 flex-1 truncate px-0.5 pt-1.5 text-center text-xs leading-4 text-gray-600">
            {b.names.short}
            <small className="block text-[11px] text-gray-500">{b.names.sub || " "}</small>
          </span>
        ))}
      </div>
      <p className="mt-3 text-xs leading-[18px] text-gray-500">
        {weekly
          ? "A period of up to two months is counted by week. A bar is the tasks finished that week; a week the period cuts, or the one still going, is lighter. Click a bar to open its tasks."
          : "A bar is the tasks finished that month; a month the period cuts, or one still going, is lighter. Click a bar to open its tasks."}
      </p>
    </div>
  );
}

/** The table beside the chart: the months before the first task fold into one row. */
function BucketTable({ data, buckets, weekly }: { data: DashboardOverTime; buckets: NamedBucket[]; weekly: boolean }) {
  type Row = { key: string; name: string; note: string; started: number; done: number; avg: string; href: string | null };
  const rows: Row[] = [];
  let lead: NamedBucket[] = [];
  const fold = () => {
    if (lead.length === 0) return;
    const name = lead.length > 1 ? `${lead[0].names.name} – ${lead[lead.length - 1].names.name}` : lead[0].names.name;
    rows.push({ key: `lead-${lead[0].from}`, name, note: "(nothing yet)", started: 0, done: 0, avg: "—", href: null });
    lead = [];
  };
  for (const b of buckets) {
    if (rows.length === 0 && b.done === 0 && b.started === 0) {
      lead.push(b);
      continue;
    }
    fold();
    rows.push({ key: b.from, name: b.names.name, note: b.names.note, started: b.started, done: b.done, avg: duration(b.avgHours, true), href: b.done > 0 ? b.href : null });
  }
  fold();
  const cell = "text-right";
  return (
    <div className="min-w-0 flex-[1_1_340px]">
      <table className="w-full table-fixed text-[13px] tabular-nums text-gray-700">
        <caption className="sr-only">Tasks started and done by {weekly ? "week" : "month"}</caption>
        <thead>
          <tr className="border-b border-gray-200 text-xs font-semibold text-gray-600">
            <th scope="col" className="w-[34%] px-1 pb-2 text-left font-semibold">
              {weekly ? "Week" : "Month"}
            </th>
            <th scope="col" className={cn(cell, "px-1 pb-2 font-semibold")}>
              Started
            </th>
            <th scope="col" className={cn(cell, "px-1 pb-2 font-semibold")}>
              Done
            </th>
            <th scope="col" className={cn(cell, "w-[32%] whitespace-nowrap px-1 pb-2 font-semibold")}>
              Avg end-to-end
            </th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.key} className="border-b border-gray-100">
              <th scope="row" className="px-1 py-2.5 text-left font-normal">
                {r.name} {r.note && <small className="text-[11px] text-gray-500">{r.note}</small>}
              </th>
              <td className={cn(cell, "px-1 py-2.5")}>{r.started}</td>
              <td className={cn(cell, "px-1 py-2.5")}>
                {r.href ? (
                  <Link to={r.href} aria-label={`Open the ${r.done} tasks done in ${r.name}`} className="font-semibold text-blue-700 hover:underline">
                    {r.done}
                  </Link>
                ) : (
                  r.done
                )}
              </td>
              <td className={cn(cell, "px-1 py-2.5")}>{r.avg}</td>
            </tr>
          ))}
        </tbody>
        <tfoot>
          <tr className="border-t border-gray-200 font-bold text-gray-900">
            <th scope="row" className="px-1 py-2.5 text-left">
              Total
            </th>
            <td className={cn(cell, "px-1 py-2.5")}>{data.started}</td>
            <td className={cn(cell, "px-1 py-2.5")}>{data.done}</td>
            <td className={cn(cell, "px-1 py-2.5")}>{duration(data.avgHours, true)}</td>
          </tr>
        </tfoot>
      </table>
    </div>
  );
}

/** On a phone the chart turns on its side: a row per month or week, its bar across, the number at the end. */
function BucketRows({ buckets, weekly }: { buckets: NamedBucket[]; weekly: boolean }) {
  const max = Math.max(1, ...buckets.map((b) => b.done));
  return (
    <>
      <ul>
        {buckets.map((b) => {
          const content = (
            <>
              <span className="grid grid-cols-[64px_minmax(0,1fr)_32px] items-center gap-2.5">
                <b className="text-sm font-semibold leading-[18px] text-gray-900">
                  {b.names.short}
                  {b.names.sub && <small className="block text-[11px] font-normal leading-[14px] text-gray-500">{b.names.sub}</small>}
                </b>
                <span className="block h-2.5">
                  <i className={cn("block h-full rounded-r", b.partial ? "bg-blue-300" : "bg-blue-600")} style={{ width: `${(b.done / max) * 100}%` }} />
                </span>
                <em className="text-right text-[15px] font-bold not-italic tabular-nums text-gray-900">{b.done}</em>
              </span>
              <span className="pl-[74px] text-xs leading-4 text-gray-600">
                {b.started} started{b.avgHours != null && ` · avg ${duration(b.avgHours, true)} end-to-end`}
              </span>
            </>
          );
          return (
            <li key={b.from} className="border-t border-gray-100 first:border-t-0">
              {b.done > 0 ? (
                <Link to={b.href} aria-label={`${b.names.long}: ${b.done} done, ${b.started} started. Open them in Delivery`} className="flex flex-col gap-1 px-4 py-3 hover:bg-gray-50">
                  {content}
                </Link>
              ) : (
                <div className="flex flex-col gap-1 px-4 py-3">{content}</div>
              )}
            </li>
          );
        })}
      </ul>
      <p className="px-4 pb-3.5 pt-1 text-xs text-gray-500">The number is the tasks done that {weekly ? "week" : "month"}. Tap a row with tasks to open them.</p>
    </>
  );
}

function TimeCard({ data }: { data: DashboardOverTime }) {
  const inside = data.insideHours;
  const between = data.betweenHours;
  const total = (inside ?? 0) + (between ?? 0);
  const longest = data.longestPhases.slice(0, 3);
  const top = longest[0]?.avgHours ?? 0;
  return (
    <section aria-labelledby="dash-time" className="overflow-hidden rounded-xl border border-gray-200 bg-surface">
      <div className="border-b border-gray-100 px-4 py-3.5">
        <h2 id="dash-time" className="text-[15px] font-semibold leading-[22px] text-gray-900">
          Where the time goes {data.avgHours != null && <span className="font-normal text-gray-500">· {duration(data.avgHours, true)} end-to-end</span>}
        </h2>
      </div>
      {inside == null || between == null || total <= 0 ? (
        <p className="px-4 py-4 text-sm text-gray-500">No task was finished in this period, so there is no time to split.</p>
      ) : (
        <div className="flex flex-wrap gap-x-10 gap-y-4 px-4 py-3.5">
          <div className="min-w-0 flex-[1_1_360px]">
            <div className="flex h-3.5 gap-0.5 overflow-hidden rounded-[7px]" role="img" aria-label={`${duration(inside, true)} inside phases, ${duration(between, true)} between them`}>
              <i className="block h-full bg-blue-600" style={{ width: `${(inside / total) * 100}%` }} />
              <i className="block h-full bg-amber-500" style={{ width: `${(between / total) * 100}%` }} />
            </div>
            <div className="mt-2.5 flex flex-wrap gap-x-4 gap-y-1.5 text-[13px] text-gray-700">
              <span className="inline-flex items-center gap-1.5">
                <span className="h-2 w-2 rounded-full bg-blue-600" aria-hidden="true" />
                <b className="whitespace-nowrap font-semibold">{duration(inside, true)}</b> inside phases
              </span>
              <span className="inline-flex items-center gap-1.5">
                <span className="h-2 w-2 rounded-full bg-amber-500" aria-hidden="true" />
                <b className="whitespace-nowrap font-semibold">{duration(between, true)}</b> between phases — waiting for an approval, a runner or a person
              </span>
            </div>
            <p className="mt-2 text-xs text-gray-500">Inside is what the phases' timings hold — a phase run again counts its last run.</p>
          </div>
          {longest.length > 0 && (
            <div className="min-w-0 flex-[1_1_300px]">
              <p className="text-[11px] font-bold uppercase leading-4 tracking-[.06em] text-gray-500">Longest phases</p>
              <div className="mt-2.5 flex flex-col gap-2">
                {longest.map((p, i) => (
                  <div key={p.phase} className="grid grid-cols-[96px_minmax(0,1fr)_48px] items-center gap-2.5 text-[13px]">
                    <span className="truncate text-gray-700">{phaseLabel(p.phase)}</span>
                    <span className="h-2 overflow-hidden rounded bg-gray-100">
                      <i className={cn("block h-full rounded", i === 0 ? "bg-amber-600" : "bg-blue-300")} style={{ width: `${Math.max(1, (p.avgHours / top) * 100)}%` }} />
                    </span>
                    <em className="text-right not-italic tabular-nums text-gray-700">{duration(p.avgHours)}</em>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>
      )}
    </section>
  );
}
