import { useState } from "react";
import { Check, ChevronLeft, ChevronRight } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { countedBy, dayLabel, fromUtc, monthStart, quickRanges, toUtc } from "./period";

const MONTH_NAMES = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
const WEEKDAYS = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"];

/**
 * A custom period: quick ranges on the left, two months to pick the first and the last day from, and Apply. A first click
 * starts a new period, the second ends it (an earlier day swaps them); no day after [today] can be picked.
 */
export function RangePicker({
  from: initialFrom,
  to: initialTo,
  today,
  onApply,
  onCancel,
}: {
  from: string;
  to: string;
  today: string;
  onApply: (from: string, to: string) => void;
  onCancel: () => void;
}) {
  const [from, setFrom] = useState(initialFrom);
  const [to, setTo] = useState<string | null>(initialTo);
  // The left of the two months on show: the one before the end's.
  const [view, setView] = useState(() => monthStart(initialTo, 1));
  const right = monthStart(view, -1);
  const nextDisabled = monthStart(right, -1) > today;
  const picking = to === null;

  const pick = (day: string) => {
    if (!picking) {
      setFrom(day);
      setTo(null);
    } else if (day < from) {
      setTo(from);
      setFrom(day);
    } else {
      setTo(day);
    }
  };

  return (
    <div role="dialog" aria-label="Custom period" className="w-[740px] max-w-[calc(100vw-2rem)] overflow-hidden rounded-xl border border-gray-200 bg-surface shadow-xl">
      <div className="flex flex-wrap">
        <div className="flex flex-[0_1_180px] flex-col gap-0.5 border-r border-gray-100 px-2 py-3.5">
          <p className="px-2.5 pb-2 text-[11px] font-bold uppercase tracking-[.06em] text-gray-500">Quick ranges</p>
          {quickRanges(today).map((r) => {
            const on = !picking && from === r.from && to === r.to;
            return (
              <button
                key={r.label}
                type="button"
                aria-pressed={on}
                onClick={() => {
                  setFrom(r.from);
                  setTo(r.to);
                  setView(monthStart(r.to, 1));
                }}
                className={cn("flex h-9 items-center gap-2 rounded-lg px-2.5 text-left text-[13px] hover:bg-gray-100", on ? "font-semibold text-gray-900" : "text-gray-700")}
              >
                <span className="grid h-4 w-4 shrink-0 place-items-center text-blue-600">{on && <Check className="h-4 w-4" strokeWidth={3} aria-hidden="true" />}</span>
                {r.label}
              </button>
            );
          })}
        </div>
        <div className="flex min-w-0 flex-[1_1_360px] flex-col gap-3.5 p-4">
          <div className="flex items-end gap-2.5">
            <Field label="From" value={dayLabel(from, true)} active={false} />
            <span className="pb-2 text-gray-400" aria-hidden="true">
              –
            </span>
            <Field label="To" value={to ? dayLabel(to, true) : ""} placeholder="Pick the last day" active={picking} />
          </div>
          <div className="flex flex-wrap gap-x-6 gap-y-4">
            <Month month={view} first from={from} to={to} today={today} onPick={pick} onPrev={() => setView(monthStart(view, 1))} />
            <Month month={right} first={false} from={from} to={to} today={today} onPick={pick} onNext={() => setView(monthStart(view, -1))} nextDisabled={nextDisabled} />
          </div>
        </div>
      </div>
      <div className="flex flex-wrap items-center gap-x-2.5 gap-y-2 border-t border-gray-100 px-4 py-3">
        <p className="min-w-0 flex-[1_1_240px] text-xs text-gray-600" aria-live="polite">
          {picking ? "Now pick the last day." : countedBy(from, to)}
        </p>
        <button type="button" onClick={onCancel} className="h-9 rounded-lg border border-gray-300 bg-surface px-3.5 text-[13px] font-semibold text-gray-700 hover:bg-gray-50">
          Cancel
        </button>
        <button
          type="button"
          disabled={picking}
          onClick={() => to && onApply(from, to)}
          className="h-9 rounded-lg bg-blue-600 px-3.5 text-[13px] font-semibold text-white hover:bg-blue-700 disabled:opacity-45 dark:hover:bg-blue-500"
        >
          Apply
        </button>
      </div>
    </div>
  );
}

function Field({ label, value, placeholder, active }: { label: string; value: string; placeholder?: string; active: boolean }) {
  return (
    <div className="flex min-w-0 flex-1 flex-col gap-1">
      <span className="text-xs font-semibold text-gray-600">{label}</span>
      <span
        className={cn(
          "flex h-9 items-center truncate rounded-lg border bg-surface px-2.5 text-sm",
          active ? "border-blue-600 shadow-[0_0_0_1px_var(--color-blue-600)]" : "border-[var(--color-control-border)]",
          value ? "text-gray-900" : "text-gray-400",
        )}
      >
        {value || placeholder}
      </span>
    </div>
  );
}

function Month({
  month,
  first,
  from,
  to,
  today,
  onPick,
  onPrev,
  onNext,
  nextDisabled,
}: {
  month: string;
  first: boolean;
  from: string;
  to: string | null;
  today: string;
  onPick: (day: string) => void;
  onPrev?: () => void;
  onNext?: () => void;
  nextDisabled?: boolean;
}) {
  const [y, m] = month.split("-").map(Number);
  const lead = (new Date(toUtc(month)).getUTCDay() + 6) % 7;
  const length = new Date(Date.UTC(y, m, 0)).getUTCDate();
  const navClass = "grid h-8 w-8 shrink-0 place-items-center rounded-lg text-gray-700 hover:bg-gray-100 disabled:text-gray-300 disabled:hover:bg-transparent";
  return (
    <div className="min-w-0 flex-[1_1_230px]">
      <div className="mb-1 flex h-8 items-center justify-between gap-2">
        {first ? (
          <button type="button" aria-label="Previous month" onClick={onPrev} className={navClass}>
            <ChevronLeft className="h-4 w-4" aria-hidden="true" />
          </button>
        ) : (
          <span className="w-8" />
        )}
        <b className="text-sm font-semibold text-gray-900">
          {MONTH_NAMES[m - 1]} {y}
        </b>
        {!first ? (
          <button type="button" aria-label="Next month" onClick={onNext} disabled={nextDisabled} className={navClass}>
            <ChevronRight className="h-4 w-4" aria-hidden="true" />
          </button>
        ) : (
          <span className="w-8" />
        )}
      </div>
      <div className="grid h-6 grid-cols-7 items-center text-center text-[11px] text-gray-500" aria-hidden="true">
        {WEEKDAYS.map((d) => (
          <span key={d}>{d}</span>
        ))}
      </div>
      <div className="grid grid-cols-7 gap-y-0.5">
        {Array.from({ length: lead }).map((_, i) => (
          <span key={`lead-${i}`} />
        ))}
        {Array.from({ length: length }).map((_, i) => {
          const day = fromUtc(Date.UTC(y, m - 1, i + 1));
          const isStart = day === from;
          const isEnd = to !== null && day === to;
          const inside = to !== null && day > from && day < to;
          const future = day > today;
          return (
            <button
              key={day}
              type="button"
              disabled={future}
              aria-pressed={isStart || isEnd}
              aria-label={`${i + 1} ${MONTH_NAMES[m - 1]} ${y}`}
              onClick={() => onPick(day)}
              className={cn(
                "h-[34px] text-[13px] tabular-nums text-gray-900",
                !future && "hover:rounded-lg hover:shadow-[inset_0_0_0_1px_var(--color-blue-600)]",
                inside && "bg-blue-50 text-blue-800",
                (isStart || isEnd) && "bg-blue-600 font-semibold text-white",
                isStart && (isEnd || to === null ? "rounded-lg" : "rounded-l-lg"),
                isEnd && !isStart && "rounded-r-lg",
                day === today && !isStart && !isEnd && "rounded-lg shadow-[inset_0_0_0_1px_var(--color-control-border)]",
                future && "cursor-default text-gray-400",
              )}
            >
              {i + 1}
            </button>
          );
        })}
      </div>
    </div>
  );
}
