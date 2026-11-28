import { useEffect, useRef, useState } from "react";
import { ChevronDown, Search, X } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { EMPTY_PIPELINE_FILTERS, hasActiveFilters, completedLabel } from "./pipelineFilter";
import type { PipelineFilterOptions, PipelineFilterState } from "./pipelineFilter";

/** A labelled button that opens a checkbox popover; closes on outside-click or Escape. */
function MultiSelectDropdown<T extends string>({
  label,
  options,
  selected,
  onChange,
}: {
  label: string;
  options: { value: T; label: string }[];
  selected: T[];
  onChange: (next: T[]) => void;
}) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) return;
    const onDocClick = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(false);
    };
    document.addEventListener("mousedown", onDocClick);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDocClick);
      document.removeEventListener("keydown", onKey);
    };
  }, [open]);

  const toggle = (value: T) =>
    onChange(selected.includes(value) ? selected.filter((v) => v !== value) : [...selected, value]);

  const count = selected.length;
  const disabled = options.length === 0;

  return (
    <div className="relative" ref={ref}>
      <button
        type="button"
        disabled={disabled}
        onClick={() => setOpen((o) => !o)}
        className={cn(
          "inline-flex items-center gap-1.5 px-3 py-2 text-sm font-medium rounded-lg border transition-colors",
          count > 0 ? "border-blue-300 bg-blue-50 text-blue-700" : "border-gray-200 bg-surface text-gray-700 hover:bg-gray-50",
          disabled && "opacity-50 cursor-not-allowed"
        )}
      >
        {label}
        {count > 0 && <span className="text-xs bg-blue-600 text-white px-1.5 py-0.5 rounded-full">{count}</span>}
        <ChevronDown className="w-3.5 h-3.5 text-gray-400" />
      </button>
      {open && (
        <div className="absolute z-20 mt-1 w-56 max-h-72 overflow-auto rounded-lg border border-gray-200 bg-surface shadow-lg py-1">
          {count > 0 && (
            <button
              type="button"
              onClick={() => onChange([])}
              className="w-full text-left px-3 py-1.5 text-xs text-gray-500 hover:bg-gray-50"
            >
              Clear selection
            </button>
          )}
          {options.map((opt) => (
            <label
              key={opt.value}
              className="flex items-center gap-2 px-3 py-1.5 text-sm text-gray-700 hover:bg-gray-50 cursor-pointer"
            >
              <input
                type="checkbox"
                checked={selected.includes(opt.value)}
                onChange={() => toggle(opt.value)}
                className="rounded border-gray-300"
              />
              <span className="truncate">{opt.label}</span>
            </label>
          ))}
        </div>
      )}
    </div>
  );
}

/**
 * Filter bar above the pipeline table: one multiselect per field plus a Clear affordance and a result count.
 * [resultCount] is how many tasks match in total (the server counts them), not how many are on this page.
 */
export function PipelineFilters({
  options,
  value,
  onChange,
  resultCount,
}: {
  options: PipelineFilterOptions;
  value: PipelineFilterState;
  onChange: (next: PipelineFilterState) => void;
  resultCount: number;
}) {
  const active = hasActiveFilters(value);

  // The search box is debounced: filtering happens server-side, so a keystroke must not be a request.
  const [text, setText] = useState(value.search);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const latest = useRef(value);
  latest.current = value;

  // Adopt a search set from outside (Clear filters, a deep link) instead of fighting it.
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
    <div className="mb-4 flex flex-wrap items-center gap-2">
      <div className="relative">
        <Search className="pointer-events-none absolute left-2.5 top-2.5 h-4 w-4 text-gray-400" />
        <input
          value={text}
          onChange={(e) => search(e.target.value)}
          placeholder="Search key or summary"
          className="w-56 rounded-lg border border-gray-200 py-2 pl-8 pr-7 text-sm placeholder:text-gray-400 focus:border-blue-400 focus:outline-none"
        />
        {text && (
          <button
            type="button"
            onClick={() => search("")}
            className="absolute right-1.5 top-2 rounded p-0.5 text-gray-400 hover:text-gray-600"
            aria-label="Clear search"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        )}
      </div>
      <label
        className={cn(
          "inline-flex cursor-pointer items-center gap-2 rounded-lg border px-3 py-2 text-sm font-medium transition-colors",
          value.mineOnly ? "border-blue-300 bg-blue-50 text-blue-700" : "border-gray-200 bg-surface text-gray-700 hover:bg-gray-50",
        )}
      >
        <input
          type="checkbox"
          checked={value.mineOnly}
          onChange={(e) => onChange({ ...value, mineOnly: e.target.checked })}
          className="rounded border-gray-300"
        />
        Only mine
      </label>
      <label
        className={cn(
          "inline-flex cursor-pointer items-center gap-2 rounded-lg border px-3 py-2 text-sm font-medium transition-colors",
          value.queuedOnly ? "border-purple-300 bg-purple-50 text-purple-700" : "border-gray-200 bg-surface text-gray-700 hover:bg-gray-50",
        )}
        title="Tasks queued for auto-start, waiting for a free session slot"
      >
        <input
          type="checkbox"
          checked={value.queuedOnly}
          onChange={(e) => onChange({ ...value, queuedOnly: e.target.checked })}
          className="rounded border-gray-300"
        />
        Queued
      </label>
      {/* No control of its own: a bar of the Dashboard's Over time sets it, and this chip is how you take it off. */}
      {value.completed && (
        <span className="inline-flex items-center gap-1.5 rounded-lg border border-green-300 bg-green-50 py-2 pl-3 pr-2 text-sm font-medium text-green-700">
          Completed: {completedLabel(value.completed)}
          <button
            type="button"
            onClick={() => onChange({ ...value, completed: "" })}
            className="rounded p-0.5 text-green-700 hover:bg-green-100 hover:text-green-900"
            aria-label="Remove the Completed filter"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </span>
      )}
      <MultiSelectDropdown
        label="Stage"
        options={options.group}
        selected={value.group}
        onChange={(next) => onChange({ ...value, group: next })}
      />
      <MultiSelectDropdown
        label="Phase"
        options={options.phase}
        selected={value.phase}
        onChange={(next) => onChange({ ...value, phase: next })}
      />
      <MultiSelectDropdown
        label="Pipeline status"
        options={options.pipelineStatus}
        selected={value.pipelineStatus}
        onChange={(next) => onChange({ ...value, pipelineStatus: next })}
      />
      <MultiSelectDropdown
        label="Jira status"
        options={options.jiraStatus}
        selected={value.jiraStatus}
        onChange={(next) => onChange({ ...value, jiraStatus: next })}
      />
      <MultiSelectDropdown
        label="Issue type"
        options={options.issueType}
        selected={value.issueType}
        onChange={(next) => onChange({ ...value, issueType: next })}
      />
      <MultiSelectDropdown
        label="Repository"
        options={options.repo}
        selected={value.repo}
        onChange={(next) => onChange({ ...value, repo: next })}
      />
      {active && (
        <button
          type="button"
          onClick={() => onChange(EMPTY_PIPELINE_FILTERS)}
          className="inline-flex items-center gap-1 px-2.5 py-2 text-sm text-gray-500 hover:text-gray-700"
        >
          <X className="w-3.5 h-3.5" /> Clear
        </button>
      )}
      {active && <span className="ml-auto text-xs text-gray-500">{resultCount} matching</span>}
    </div>
  );
}
