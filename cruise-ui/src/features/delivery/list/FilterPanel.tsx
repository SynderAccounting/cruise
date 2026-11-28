import { useEffect, useRef, useState } from "react";
import { Check, Search, SlidersHorizontal, X } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { EMPTY_PIPELINE_FILTERS, completedLabel } from "../pipelineFilter";
import type { PipelineFilterOptions, PipelineFilterState } from "../pipelineFilter";

/** The fields the Filters button holds, in the panel's order: [key] in the state, its label, its options. */
type Field = "group" | "phase" | "pipelineStatus" | "jiraStatus" | "issueType" | "repo";
const FIELDS: { key: Field; label: string }[] = [
  { key: "group", label: "Stage" },
  { key: "phase", label: "Phase" },
  { key: "pipelineStatus", label: "Pipeline status" },
  { key: "jiraStatus", label: "Jira status" },
  { key: "issueType", label: "Issue type" },
  { key: "repo", label: "Repository" },
];

/** How many of the Filters button's filters are on: a field with any value picked, and Queued. */
function filtersOn(value: PipelineFilterState): number {
  return FIELDS.filter((f) => value[f.key].length > 0).length + (value.queuedOnly ? 1 : 0);
}

/**
 * The search box. Filtering happens on the server, so a keystroke is not a request: the text is sent 350 ms after the
 * last one, and a search set from outside (Clear all, a deep link) is taken over instead of fought.
 */
export function SearchBox({ value, onChange, className }: { value: PipelineFilterState; onChange: (next: PipelineFilterState) => void; className?: string }) {
  const [text, setText] = useState(value.search);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const latest = useRef(value);
  latest.current = value;
  useEffect(() => setText(value.search), [value.search]);
  useEffect(
    () => () => {
      if (timer.current) clearTimeout(timer.current);
    },
    [],
  );
  const search = (next: string) => {
    setText(next);
    if (timer.current) clearTimeout(timer.current);
    // latest.current, not the captured value: another filter may have changed while the timer was pending.
    timer.current = setTimeout(() => onChange({ ...latest.current, search: next }), 350);
  };
  return (
    <div className={cn("relative min-w-0", className)}>
      <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-faint" aria-hidden="true" />
      <input
        type="search"
        value={text}
        onChange={(e) => search(e.target.value)}
        placeholder="Search key or summary"
        aria-label="Search key or summary"
        className="h-11 w-full rounded-lg border border-border-strong bg-surface pl-9 pr-9 text-sm text-fg placeholder:text-faint focus:border-blue-500 focus:outline-none focus:ring-2 focus:ring-blue-500/30 tablet:h-10 [&::-webkit-search-cancel-button]:hidden"
      />
      {text && (
        <button
          type="button"
          onClick={() => search("")}
          aria-label="Clear search"
          className="absolute right-1 top-1/2 grid h-9 w-9 -translate-y-1/2 place-items-center rounded-md text-faint hover:text-fg"
        >
          <X className="h-4 w-4" aria-hidden="true" />
        </button>
      )}
    </div>
  );
}

/** The Only mine toggle: on by default, so it stays in sight rather than in the panel. */
export function MineToggle({ value, onChange }: { value: PipelineFilterState; onChange: (next: PipelineFilterState) => void }) {
  return (
    <button
      type="button"
      aria-pressed={value.mineOnly}
      onClick={() => onChange({ ...value, mineOnly: !value.mineOnly })}
      className={cn(
        "inline-flex h-11 shrink-0 items-center gap-2 rounded-lg border px-3 text-sm font-medium tablet:h-10",
        value.mineOnly ? "border-blue-200 bg-blue-50 text-blue-700" : "border-border-strong bg-surface text-fg-2 hover:bg-sunken",
      )}
    >
      {value.mineOnly && <Check className="h-4 w-4" aria-hidden="true" />}
      Only mine
    </button>
  );
}

const OPTION = "inline-flex min-h-9 items-center rounded-full border px-3 text-[13px] font-medium";

/** The panel's content: Queued, then a row of toggles per field. Every pick applies at once. */
function FilterGroups({
  options,
  value,
  onChange,
  pageSize,
  onPageSize,
}: {
  options: PipelineFilterOptions;
  value: PipelineFilterState;
  onChange: (next: PipelineFilterState) => void;
  pageSize?: number;
  onPageSize?: (size: number) => void;
}) {
  const toggle = (field: Field, v: string) => {
    const selected = value[field] as string[];
    onChange({ ...value, [field]: selected.includes(v) ? selected.filter((x) => x !== v) : [...selected, v] });
  };
  return (
    <div className="flex flex-col gap-4">
      <label className="flex min-h-11 cursor-pointer items-center gap-3 text-sm text-fg-2" title="Tasks queued for auto-start, waiting for a free session slot">
        <input
          type="checkbox"
          role="switch"
          checked={value.queuedOnly}
          onChange={(e) => onChange({ ...value, queuedOnly: e.target.checked })}
          className="peer sr-only"
        />
        <span
          aria-hidden="true"
          className="relative inline-block h-4 w-7 shrink-0 rounded-full bg-toggle-off transition-colors peer-checked:bg-blue-600 peer-focus-visible:ring-2 peer-focus-visible:ring-blue-500 after:absolute after:left-0.5 after:top-0.5 after:h-3 after:w-3 after:rounded-full after:bg-white after:transition-[left] peer-checked:after:left-3.5"
        />
        Queued only — waiting for a session slot
      </label>
      {FIELDS.map((field) => {
        const opts = options[field.key] as { value: string; label: string }[];
        if (opts.length === 0) return null;
        const selected = value[field.key] as string[];
        return (
          <fieldset key={field.key} className="flex flex-col gap-1.5">
            <legend className="mb-1.5 text-xs font-bold uppercase tracking-wider text-muted">{field.label}</legend>
            <div className="flex flex-wrap gap-1.5">
              {opts.map((o) => {
                const on = selected.includes(o.value);
                return (
                  <button
                    key={o.value}
                    type="button"
                    aria-pressed={on}
                    onClick={() => toggle(field.key, o.value)}
                    className={cn(OPTION, on ? "border-blue-200 bg-blue-50 font-semibold text-blue-700" : "border-border bg-surface text-fg-2 hover:bg-sunken")}
                  >
                    {o.label}
                  </button>
                );
              })}
            </div>
          </fieldset>
        );
      })}
      {pageSize !== undefined && onPageSize && (
        <fieldset className="flex flex-col gap-1.5">
          <legend className="mb-1.5 text-xs font-bold uppercase tracking-wider text-muted">Per page</legend>
          <div className="flex flex-wrap gap-1.5">
            {[10, 25, 50, 100].map((n) => (
              <button
                key={n}
                type="button"
                aria-pressed={pageSize === n}
                onClick={() => onPageSize(n)}
                className={cn(OPTION, pageSize === n ? "border-blue-200 bg-blue-50 font-semibold text-blue-700" : "border-border bg-surface text-fg-2 hover:bg-sunken")}
              >
                {n}
              </button>
            ))}
          </div>
        </fieldset>
      )}
    </div>
  );
}

/**
 * Filters · N: every filter but the search and Only mine, behind one button. On a phone it opens a sheet whose main
 * button says how many tasks match; on a tablet a panel under the button, which a click outside or Escape closes.
 */
export function FiltersButton({
  options,
  value,
  onChange,
  resultCount,
  phone,
  pageSize,
  onPageSize,
}: {
  options: PipelineFilterOptions;
  value: PipelineFilterState;
  onChange: (next: PipelineFilterState) => void;
  resultCount: number;
  phone: boolean;
  pageSize: number;
  onPageSize: (size: number) => void;
}) {
  const [open, setOpen] = useState(false);
  const button = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLDivElement>(null);
  const on = filtersOn(value);
  // The panel's Clear all clears what the panel holds: the search, Only mine and a Dashboard month (a chip of its own) stay.
  const clearPanel = () => onChange({ ...EMPTY_PIPELINE_FILTERS, search: value.search, mineOnly: value.mineOnly, completed: value.completed });

  // The tablet's panel: a click outside or Escape closes it, and the focus goes back to the button.
  useEffect(() => {
    if (!open || phone) return;
    const onDown = (e: MouseEvent) => {
      if (!panel.current?.contains(e.target as Node) && !button.current?.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setOpen(false);
        button.current?.focus();
      }
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    panel.current?.querySelector<HTMLElement>("input, button")?.focus();
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [open, phone]);

  const trigger = (
    <button
      ref={button}
      type="button"
      aria-expanded={open}
      aria-haspopup="dialog"
      onClick={() => setOpen((v) => !v)}
      className={cn(
        "inline-flex h-11 shrink-0 items-center gap-2 rounded-lg border px-3 text-sm font-medium tablet:h-10",
        on > 0 ? "border-blue-200 bg-blue-50 text-blue-700" : "border-border-strong bg-surface text-fg-2 hover:bg-sunken",
      )}
    >
      <SlidersHorizontal className="h-4 w-4" aria-hidden="true" />
      Filters
      {on > 0 && <span className="min-w-5 rounded-full bg-blue-600 px-1.5 text-center text-xs font-bold leading-5 text-white">{on}</span>}
    </button>
  );

  if (phone) {
    return (
      <>
        {trigger}
        {open && (
          <ResponsiveDialog
            title="Filters"
            onClose={() => setOpen(false)}
            returnFocus={button.current}
            footer={
              <DialogActions>
                <button type="button" onClick={clearPanel} className="rounded-lg border border-border-strong bg-surface px-4 text-sm font-medium text-fg-2 hover:bg-sunken">
                  Clear all
                </button>
                <button type="button" onClick={() => setOpen(false)} className="rounded-lg bg-blue-600 px-4 text-sm font-semibold text-white hover:bg-blue-700 dark:hover:bg-blue-500">
                  Show {resultCount} {resultCount === 1 ? "task" : "tasks"}
                </button>
              </DialogActions>
            }
          >
            <FilterGroups options={options} value={value} onChange={onChange} pageSize={pageSize} onPageSize={onPageSize} />
          </ResponsiveDialog>
        )}
      </>
    );
  }
  return (
    <div className="relative">
      {trigger}
      {open && (
        <div
          ref={panel}
          role="dialog"
          aria-label="Filters"
          className="absolute right-0 top-full z-30 mt-2 flex max-h-[min(70dvh,560px)] w-[min(520px,calc(100vw-120px))] flex-col rounded-xl border border-border bg-surface shadow-xl"
        >
          <div className="min-h-0 flex-1 overflow-y-auto p-4">
            <FilterGroups options={options} value={value} onChange={onChange} />
          </div>
          <div className="flex shrink-0 justify-end gap-2 border-t border-border-soft px-4 py-3">
            <button type="button" onClick={clearPanel} className="h-9 rounded-lg border border-border-strong bg-surface px-3 text-[13px] font-medium text-fg-2 hover:bg-sunken">
              Clear all
            </button>
            <button
              type="button"
              onClick={() => {
                setOpen(false);
                button.current?.focus();
              }}
              className="h-9 rounded-lg bg-blue-600 px-3 text-[13px] font-semibold text-white hover:bg-blue-700 dark:hover:bg-blue-500"
            >
              Done
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

/** The filters that are on, as chips: each × takes one off, Clear all every one but Only mine. */
export function ActiveFilterChips({
  options,
  value,
  onChange,
}: {
  options: PipelineFilterOptions;
  value: PipelineFilterState;
  onChange: (next: PipelineFilterState) => void;
}) {
  const chips: { key: string; label: string; detail: string; clear: () => void }[] = [];
  if (value.queuedOnly) chips.push({ key: "queued", label: "Queued only", detail: "", clear: () => onChange({ ...value, queuedOnly: false }) });
  // No control of its own: a bar of the Dashboard's Over time sets it, and this chip is how you take it off.
  if (value.completed) chips.push({ key: "month", label: "Completed", detail: completedLabel(value.completed), clear: () => onChange({ ...value, completed: "" }) });
  for (const field of FIELDS) {
    const selected = value[field.key] as string[];
    if (selected.length === 0) continue;
    const labels = selected.map((v) => (options[field.key] as { value: string; label: string }[]).find((o) => o.value === v)?.label ?? v);
    chips.push({ key: field.key, label: field.label, detail: labels.join(", "), clear: () => onChange({ ...value, [field.key]: [] }) });
  }
  if (chips.length === 0) return null;
  return (
    <div className="flex flex-wrap items-center gap-1.5">
      {chips.map((c) => (
        <span key={c.key} className="inline-flex min-h-8 max-w-full items-center gap-1 rounded-full bg-sunken py-0.5 pl-3 pr-1 text-[13px] text-fg-2">
          <span className="min-w-0 truncate">
            {c.label}
            {c.detail && (
              <>
                : <b className="font-semibold text-fg">{c.detail}</b>
              </>
            )}
          </span>
          <button type="button" onClick={c.clear} aria-label={`Remove the ${c.label} filter`} className="grid h-7 w-7 shrink-0 place-items-center rounded-full text-muted hover:bg-gray-200 hover:text-fg">
            <X className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        </span>
      ))}
      {/* Clears every chip shown here — the Dashboard month's too; the search and Only mine are not chips and stay. */}
      <button
        type="button"
        onClick={() => onChange({ ...EMPTY_PIPELINE_FILTERS, search: value.search, mineOnly: value.mineOnly })}
        className="h-8 px-1.5 text-[13px] font-medium text-link hover:underline"
      >
        Clear all
      </button>
    </div>
  );
}
