import type { OverTimeBucket } from "./api";

/**
 * The Dashboard's period for "Over time": days as `YYYY-MM-DD`, both ends included, in UTC — the days the server counts by
 * and the Delivery list's Completed filter takes.
 */
export type PeriodKey = "m1" | "m3" | "m6" | "y1" | "custom";

export interface Period {
  key: PeriodKey;
  from: string;
  to: string;
}

/** The quick periods: this month, and the months before it back to the first day. */
export const PRESETS: { key: Exclude<PeriodKey, "custom">; label: string; months: number }[] = [
  { key: "m1", label: "Month", months: 1 },
  { key: "m3", label: "3 months", months: 3 },
  { key: "m6", label: "6 months", months: 6 },
  { key: "y1", label: "Year", months: 12 },
];

export const DEFAULT_PERIOD_KEY: PeriodKey = "m3";

const DAY_MS = 86_400_000;

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

const ISO_DAY = /^\d{4}-\d{2}-\d{2}$/;

/** Today's date in UTC, as the server counts it. */
export function todayIso(now: Date = new Date()): string {
  return now.toISOString().slice(0, 10);
}

export function toUtc(iso: string): number {
  return Date.parse(`${iso}T00:00:00Z`);
}

export function fromUtc(ms: number): string {
  return new Date(ms).toISOString().slice(0, 10);
}

export function addDays(iso: string, days: number): string {
  return fromUtc(toUtc(iso) + days * DAY_MS);
}

/** How many days [from]–[to] holds, both included. */
export function daysIn(from: string, to: string): number {
  return Math.round((toUtc(to) - toUtc(from)) / DAY_MS) + 1;
}

/** Up to this many days a period is counted by week — the server's own limit. */
export const WEEKLY_UP_TO_DAYS = 62;

/** What a period of [from]–[to] will be counted by, said under the calendar and in the phone's sheet. */
export function countedBy(from: string, to: string): string {
  const days = daysIn(from, to);
  return `${days} ${days === 1 ? "day" : "days"} · counted by ${days <= WEEKLY_UP_TO_DAYS ? "week" : "month"}`;
}

/** The first day of the month [monthsBack] months before [iso]'s. */
export function monthStart(iso: string, monthsBack = 0): string {
  const [y, m] = iso.split("-").map(Number);
  return fromUtc(Date.UTC(y, m - 1 - monthsBack, 1));
}

/** The last day of [iso]'s month. */
export function monthEnd(iso: string): string {
  const [y, m] = iso.split("-").map(Number);
  return fromUtc(Date.UTC(y, m, 0));
}

/** The period of a preset, up to [today]. */
export function presetPeriod(key: Exclude<PeriodKey, "custom">, today: string = todayIso()): Period {
  const months = PRESETS.find((p) => p.key === key)?.months ?? 3;
  return { key, from: monthStart(today, months - 1), to: today };
}

/**
 * The period the address names — `?period=m6`, or `?from=…&to=…` for a custom one — or the default. A custom period's
 * end is never later than today, and a start after the end is no period at all.
 */
export function periodFromParams(params: URLSearchParams, today: string = todayIso()): Period {
  const from = params.get("from") ?? "";
  const to = params.get("to") ?? "";
  if (ISO_DAY.test(from) && ISO_DAY.test(to) && !Number.isNaN(toUtc(from)) && !Number.isNaN(toUtc(to))) {
    const end = to > today ? today : to;
    if (from <= end) return { key: "custom", from, to: end };
  }
  const key = params.get("period");
  const preset = PRESETS.find((p) => p.key === key);
  return presetPeriod(preset?.key ?? (DEFAULT_PERIOD_KEY as Exclude<PeriodKey, "custom">), today);
}

/** [period] written into [params]: the default leaves the address clean. */
export function periodToParams(period: Period, params: URLSearchParams): URLSearchParams {
  const next = new URLSearchParams(params);
  next.delete("period");
  next.delete("from");
  next.delete("to");
  if (period.key === "custom") {
    next.set("from", period.from);
    next.set("to", period.to);
  } else if (period.key !== DEFAULT_PERIOD_KEY) {
    next.set("period", period.key);
  }
  return next;
}

/** `2026-07-15` → `15 Jul`, with the year when asked. */
export function dayLabel(iso: string, withYear = false): string {
  const [y, m, d] = iso.split("-").map(Number);
  return `${d} ${MONTHS[m - 1]}${withYear ? ` ${y}` : ""}`;
}

/** `15 Jul – 31 Oct 2026` — as the Delivery list's Completed chip names the same days. */
export { rangeLabel as rangeText } from "@/features/delivery/pipelineFilter";

/** The quick ranges of the custom picker, up to [today]. */
export function quickRanges(today: string = todayIso()): { label: string; from: string; to: string }[] {
  const [y, m] = today.split("-").map(Number);
  const quarterStart = fromUtc(Date.UTC(y, Math.floor((m - 1) / 3) * 3, 1));
  const lastQuarterStart = monthStart(quarterStart, 3);
  return [
    { label: "This quarter", from: quarterStart, to: today },
    { label: "Last quarter", from: lastQuarterStart, to: addDays(quarterStart, -1) },
    { label: "This year", from: `${y}-01-01`, to: today },
    { label: "Last year", from: `${y - 1}-01-01`, to: `${y - 1}-12-31` },
  ];
}

/** What the Delivery list's Completed filter takes for a bucket: its month when it is a whole one, else its days. */
export function completedValue(from: string, to: string): string {
  if (from.endsWith("-01") && to === monthEnd(from)) return from.slice(0, 7);
  return `${from}..${to}`;
}

/** How a bucket is named on the chart's axis, in the table and in its tooltip. */
export interface BucketNames {
  /** On the axis: `Jul`, `1–7 Nov`. */
  short: string;
  /** Under it, small: `so far`, `from 15`, a year where it changes. */
  sub: string;
  /** In the table: `Jul 2026`, `1–7 Nov`. */
  name: string;
  /** Beside the name, small: `(15–31)`, `(so far)`. */
  note: string;
  /** In full: `15–31 July 2026`, `July 2026, so far`. */
  long: string;
}

const MONTH_NAMES = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];

export function bucketNames(bucket: OverTimeBucket, unit: "MONTH" | "WEEK", previous: OverTimeBucket | null, today: string): BucketNames {
  const [fy, fm, fd] = bucket.from.split("-").map(Number);
  const [, tm, td] = bucket.to.split("-").map(Number);
  const running = bucket.to >= today;
  if (unit === "WEEK") {
    const days = fm === tm ? (fd === td ? `${fd} ${MONTHS[fm - 1]}` : `${fd}–${td} ${MONTHS[fm - 1]}`) : `${fd} ${MONTHS[fm - 1]}–${td} ${MONTHS[tm - 1]}`;
    return {
      short: days,
      sub: running ? "so far" : "",
      name: days,
      note: running ? "(so far)" : "",
      long: `${days} ${fy}${running ? ", so far" : ""}`,
    };
  }
  const whole = bucket.from === monthStart(bucket.from) && bucket.to === monthEnd(bucket.from);
  const cutStart = bucket.from !== monthStart(bucket.from);
  const span = `${fd}–${td}`;
  const yearChanged = !previous || previous.from.slice(0, 4) !== bucket.from.slice(0, 4);
  return {
    short: MONTHS[fm - 1],
    sub: running ? "so far" : cutStart ? `from ${fd}` : !whole ? `to ${td}` : yearChanged ? String(fy) : "",
    name: `${MONTHS[fm - 1]} ${fy}`,
    note: running ? `(to ${td})` : whole ? "" : `(${span})`,
    long: running ? `${MONTH_NAMES[fm - 1]} ${fy}, so far` : whole ? `${MONTH_NAMES[fm - 1]} ${fy}` : `${span} ${MONTH_NAMES[fm - 1]} ${fy}`,
  };
}

/** Hours as a short duration: `11m`, `5.3h`, `1.3d`; with [spaced], `1.3 d`. Nothing measured reads `—`. */
export function duration(hours: number | null | undefined, spaced = false): string {
  if (hours == null) return "—";
  const gap = spaced ? " " : "";
  if (hours < 1) return `${Math.round(hours * 60)}${gap}m`;
  if (hours < 24) return `${hours.toFixed(1)}${gap}h`;
  return `${(hours / 24).toFixed(1)}${gap}d`;
}
