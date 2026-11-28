import { useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { ChevronDown, Info, Lock } from "lucide-react";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import type { SettingsViewEntry } from "../api";
import { keyText } from "../fieldMeta";
import { ValueSummary } from "../SettingRow";
import { jsonSummary, msToMin, parseJson } from "../values";
import { FieldMenu } from "./FieldMenu";
import { SUMMARY_NOUNS, type ScopeLabels } from "./sections";
import { shortValue, type FieldState, type SettingsDraft } from "./useSettingsDraft";

/** The editors a row edits in place; every other one (JSON, pickers, secrets, minutes) opens the side panel. */
const INLINE = new Set(["TOGGLE", "NUMBER", "TEXT"]);

/** Whether [entry] is edited in its row rather than in the side panel. */
function editsInline(entry: SettingsViewEntry): boolean {
  return !entry.encrypted && INLINE.has(entry.editor);
}

const CONTROL = "h-[var(--ctrl-h)] rounded-lg border bg-surface text-[length:var(--label-size)] text-gray-900 disabled:cursor-not-allowed";

/**
 * One setting of the workspace: its name with a badge for where the value comes from or what changed, its help
 * (two lines and Show more; behind (i) in Compact), its control, and the ⋯ menu. A value not set on this page is locked
 * behind Override (the organization's) or Set for the project (a built-in default); a change waits for Save changes.
 */
export function SettingField({
  entry,
  state,
  draft,
  organization,
  labels,
  compact,
  touch,
  first,
  flash = false,
  note,
  blocked,
  onEdit,
}: {
  entry: SettingsViewEntry;
  state: FieldState;
  draft: SettingsDraft;
  organization: string;
  labels: ScopeLabels;
  compact: boolean;
  touch: boolean;
  first: boolean;
  /** Picked in the search a moment ago: marked until the moment passes. */
  flash?: boolean;
  /** A line under its help: who else has a value of it (the projects that keep their own of a default). */
  note?: ReactNode;
  /** Why it cannot be set yet — another setting comes first: its control and its Set are off, and the line says why. */
  blocked?: string;
  onEdit: (entry: SettingsViewEntry) => void;
}) {
  const orgSlug = useOrgSlug();
  const text = keyText(entry.key);
  const help = text.help ?? entry.description ?? undefined;
  const [helpOpen, setHelpOpen] = useState(false);
  const fieldId = `setting-${entry.key}`;
  const nameId = `${fieldId}-name`;
  const toggle = entry.editor === "TOGGLE";
  const inline = editsInline(entry);
  // Off for good: the caller may not change it, or another setting comes first.
  const disabled = state.readOnly || !!blocked;
  // Not set on this page yet: its inline control looks and works as an editable one, and the first touch starts the page's own value.
  const soft = state.locked && inline && !disabled;
  const hintId = `${fieldId}-hint`;
  const hint = soft && !compact ? lockedHint(state, organization, labels, toggle || !!text.choices?.length) : null;
  const describedBy = hint ? hintId : undefined;
  const startOwn = () => {
    if (soft) draft.open(entry);
  };
  const overrideLabel = state.fromOrganization ? "Override" : labels.set;
  // Opened with Override and left as it was is no change: only a different value looks changed (and is saved).
  const changedLook = state.dirty;
  const longHelp = typeof help !== "string" || help.length > 110;
  const badge = badgeOf(entry, state, organization, labels, inline);

  const control = () => {
    if (state.readOnly) return <ValueSummary editor={entry.editor} settingKey={entry.key} value={entry.value ?? ""} hasValue={entry.hasValue} secret={entry.encrypted} />;
    if (toggle) {
      const on = state.value === "true";
      return (
        <button
          id={fieldId}
          type="button"
          role="switch"
          aria-checked={on}
          aria-labelledby={nameId}
          disabled={disabled}
          aria-describedby={describedBy}
          onClick={() => {
            startOwn();
            draft.setValue(entry, on ? "false" : "true");
          }}
          className={cn("flex shrink-0 items-center disabled:cursor-not-allowed", touch ? "h-11" : "h-8")}
        >
          <span
            className={cn(
              "flex items-center rounded-full p-[3px] transition-colors",
              touch ? "h-7 w-12" : "h-[22px] w-[38px]",
              on ? "justify-end bg-blue-600" : "justify-start bg-toggle-off",
              changedLook && "ring-3 ring-changed-ring",
            )}
          >
            <span className={cn("rounded-full bg-white shadow", touch ? "h-[22px] w-[22px]" : "h-4 w-4")} />
          </span>
        </button>
      );
    }
    if (inline && text.choices?.length) {
      return (
        <span className={cn("relative block", touch ? "w-full" : "w-64 max-w-full")}>
          <select
            id={fieldId}
            value={state.value}
            disabled={disabled}
            aria-describedby={describedBy}
            onFocus={startOwn}
            onChange={(e) => draft.setValue(entry, e.target.value)}
            className={cn(CONTROL, "w-full appearance-none pl-2.5 pr-8", changedLook ? "border-amber-500 ring-3 ring-changed-ring" : "border-control-border")}
          >
            {!text.choices.some((choice) => choice.value === state.value) && <option value={state.value}>{state.value || "—"}</option>}
            {text.choices.map((choice) => (
              <option key={choice.value} value={choice.value}>
                {choice.label}
              </option>
            ))}
          </select>
          <ChevronDown className="pointer-events-none absolute right-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-gray-500" aria-hidden="true" />
        </span>
      );
    }
    if (inline && entry.editor === "NUMBER") {
      const step = (by: number) => {
        const next = (Number.parseInt(state.value, 10) || 0) + by;
        startOwn();
        draft.setValue(entry, String(Math.max(text.min ?? 0, next)));
      };
      return (
        <span className={cn(CONTROL, "flex items-center", touch && "w-full", changedLook ? "border-amber-500 ring-3 ring-changed-ring" : "border-control-border")}>
          <button type="button" aria-label={`Decrease ${text.label}`} disabled={disabled} onClick={() => step(-1)} className="h-full w-[var(--ctrl-h)] text-gray-600 disabled:cursor-not-allowed">
            −
          </button>
          <input
            id={fieldId}
            type="text"
            inputMode="numeric"
            value={state.value}
            disabled={disabled}
            readOnly={soft}
            aria-describedby={describedBy}
            onFocus={startOwn}
            onChange={(e) => draft.setValue(entry, e.target.value.replace(/[^\d-]/g, ""))}
            className={cn("h-full min-w-0 cursor-text bg-transparent text-center font-semibold outline-none disabled:cursor-not-allowed", touch ? "flex-1" : "w-16")}
          />
          <button type="button" aria-label={`Increase ${text.label}`} disabled={disabled} onClick={() => step(1)} className="h-full w-[var(--ctrl-h)] text-gray-600 disabled:cursor-not-allowed">
            +
          </button>
        </span>
      );
    }
    if (inline) {
      return (
        <input
          id={fieldId}
          type="text"
          value={state.value}
          placeholder={text.placeholder}
          disabled={disabled}
          readOnly={soft}
          aria-describedby={describedBy}
          onFocus={startOwn}
          onChange={(e) => draft.setValue(entry, e.target.value)}
          className={cn(
            CONTROL,
            "px-2.5",
            touch ? "w-full" : "w-64 max-w-full",
            !state.value.includes(" ") && "font-mono text-[13px]",
            changedLook ? "border-amber-500 ring-3 ring-changed-ring" : "border-control-border",
          )}
        />
      );
    }
    const action = state.locked ? overrideLabel : entry.encrypted ? (entry.hasValue || state.dirty ? "Replace" : "Set") : "Edit";
    return (
      <>
        <span className="min-w-0 flex-1">
          <ComplexSummary entry={entry} value={state.value} dirty={state.dirty} />
        </span>
        <button
          id={fieldId}
          type="button"
          aria-haspopup="dialog"
          disabled={!!blocked}
          onClick={() => {
            if (state.locked) draft.open(entry);
            onEdit(entry);
          }}
          className={cn(CONTROL, "shrink-0 border-gray-300 px-3 text-[13px] font-medium hover:bg-gray-50 disabled:opacity-50", touch && "h-11")}
        >
          {action}
        </button>
      </>
    );
  };

  return (
    <div
      id={`field-${entry.key}`}
      // Focusable only by script: a read-only setting the search picked has no control of its own to take the focus.
      tabIndex={-1}
      className={cn(
        "relative flex scroll-mt-24 flex-wrap items-center gap-x-6 gap-y-2 py-[var(--row-py)] pl-[var(--row-px)] outline-none transition-colors duration-500",
        touch ? "pr-14" : "pr-[calc(var(--row-px)+2.5rem)]",
        !first && "border-t border-gray-100",
        flash && "bg-accent-soft ring-2 ring-inset ring-blue-300 dark:ring-blue-500",
      )}
    >
      <div className={cn("min-w-0", toggle ? "flex-1" : touch ? "basis-full" : "flex-[1_1_260px]")}>
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <span id={nameId} className="text-[length:var(--label-size)] font-medium text-gray-900">
            {inline && !toggle && !state.readOnly ? <label htmlFor={fieldId}>{text.label}</label> : text.label}
          </span>
          {badge && (
            <span
              className={cn(
                "whitespace-nowrap rounded-md border px-1.5 text-[11px] font-semibold leading-[18px]",
                badge.changed ? "border-changed-border bg-changed-soft text-changed" : "border-transparent bg-gray-100 text-gray-600",
              )}
            >
              {badge.text}
            </span>
          )}
          {compact && help && (
            <button
              type="button"
              aria-label={`About ${text.label}`}
              aria-expanded={helpOpen}
              onClick={() => setHelpOpen(!helpOpen)}
              className="grid h-6 w-6 place-items-center rounded-md text-gray-500 hover:text-gray-900"
            >
              <Info className="h-3.5 w-3.5" aria-hidden="true" />
            </button>
          )}
          {(state.dirty || state.overriding) && (
            <button
              type="button"
              onClick={() => (state.resetPending ? draft.undoReset(entry) : draft.cancelOpen(entry))}
              className="min-h-6 rounded-md px-1.5 text-xs font-medium text-link hover:underline"
            >
              {state.dirty && !state.added ? "Undo" : "Cancel"}
            </button>
          )}
        </div>
        {help && (!compact || helpOpen) && (
          <div className={cn("mt-0.5 text-[length:var(--help-size)] leading-snug text-gray-600", !helpOpen && "line-clamp-2")}>{help}</div>
        )}
        {help && !compact && longHelp && (
          <button
            type="button"
            aria-expanded={helpOpen}
            onClick={() => setHelpOpen(!helpOpen)}
            className="mt-0.5 min-h-6 text-xs font-medium text-link hover:underline"
          >
            {helpOpen ? "Show less" : "Show more"}
          </button>
        )}
        {hint && (
          <p id={hintId} className="mt-1 text-xs text-gray-500">
            {hint}
          </p>
        )}
        {note && <div className="mt-1 text-xs text-gray-600">{note}</div>}
        {blocked && (
          <p className="mt-1 flex items-start gap-1.5 text-xs font-medium text-amber-800 dark:text-amber-300">
            <Lock className="mt-px h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{blocked}</span>
          </p>
        )}
        {state.error && (
          <p role="alert" className="mt-1 text-xs font-medium text-red-700">
            {state.error}
          </p>
        )}
      </div>

      <div className={cn("flex min-w-0 items-center gap-2", toggle ? "shrink-0" : touch ? "basis-full flex-wrap" : "flex-[0_1_auto] flex-wrap justify-end", !inline && !touch && "flex-[1_1_300px]")}>
        <div className={cn("flex min-w-0 items-center gap-2", !inline && "flex-1", touch && !toggle && "w-full", disabled && state.locked && inline && "opacity-60")}>{control()}</div>
        {state.locked && inline && (
          <button
            id={`override-${entry.key}`}
            type="button"
            disabled={!!blocked}
            onClick={() => draft.open(entry)}
            className={cn(CONTROL, "shrink-0 border-gray-300 px-3 text-[13px] font-medium hover:bg-gray-50 disabled:opacity-50", touch && "h-11")}
          >
            {overrideLabel}
          </button>
        )}
        {state.readOnly &&
          (state.readOnlyNote ? (
            <span className="text-[13px] text-gray-600">{state.readOnlyNote}</span>
          ) : state.orgManaged ? (
            <span className="text-[13px] text-gray-600">Changed by an organization manager</span>
          ) : labels.orgLink ? (
            <Link to={orgPath(orgSlug, "settings")} className="text-[13px] font-medium text-link hover:underline">
              Edit in organization settings
            </Link>
          ) : (
            <span className="text-[13px] text-gray-600">Set in organization settings</span>
          ))}
      </div>

      <div className={cn("absolute right-[calc(var(--row-px)-0.5rem)]", touch ? "top-1" : "top-1/2 -translate-y-1/2")}>
        <FieldMenu
          settingKey={entry.key}
          label={text.label}
          resetLabel={labels.reset(organization)}
          canReset={state.canReset}
          resetPending={state.resetPending}
          orgKey={labels.orgLink && entry.homeLevel === "ORG"}
          hasHelp={!!help}
          helpOpen={helpOpen}
          touch={touch}
          onReset={() => draft.reset(entry)}
          onUndoReset={() => draft.undoReset(entry)}
          onToggleHelp={() => setHelpOpen(!helpOpen)}
        />
      </div>
    </div>
  );
}

/** The quiet line under a control that shows a value from elsewhere: touching the control starts this page's own. */
function lockedHint(state: FieldState, organization: string, labels: ScopeLabels, picks: boolean): string {
  const verb = picks ? "change" : "type";
  return state.fromOrganization
    ? `From ${organization} · ${verb} to override for ${labels.name}`
    : `Default · ${verb} to set for ${labels.name}`;
}

function badgeOf(
  entry: SettingsViewEntry,
  state: FieldState,
  organization: string,
  labels: ScopeLabels,
  inline: boolean,
): { text: string; changed: boolean } | null {
  if (state.resetPending) return { text: labels.resetBadge(organization), changed: true };
  if (state.added) return { text: "new default", changed: true };
  const opening = state.fromOrganization ? `overriding ${organization}` : `setting for ${labels.name}`;
  if (state.dirty) {
    if (entry.encrypted) return { text: "replaced", changed: true };
    if (!inline) return { text: "edited", changed: true };
    return { text: state.value === state.before ? opening : `was ${shortValue(entry, state.before)}`, changed: true };
  }
  if (!state.own && entry.source === "ORG") return { text: organization, changed: false };
  // A secret has no built-in value: one not set says Not set beside it, and needs no badge.
  if (!state.own && entry.source === "DEFAULT" && !entry.encrypted) return { text: "Default", changed: false };
  return null;
}

/** A value the side panel edits, said in a line: how many entries and the first of them, a secret as Set or Not set. */
function ComplexSummary({ entry, value, dirty }: { entry: SettingsViewEntry; value: string; dirty: boolean }) {
  if (entry.encrypted) return <span className="text-sm text-gray-700">{dirty ? "A new value waits to be saved" : entry.hasValue ? "Set" : "Not set"}</span>;
  if (value === "") return <span className="text-sm text-gray-500">{entry.source === "DEFAULT" ? "Built-in default" : "Empty"}</span>;
  if (entry.editor === "MINUTES_FROM_MS") return <span className="text-sm text-gray-900">{msToMin(value)} min</span>;
  const listed = entry.editor === "CUSTOM:github-users" || entry.editor === "CUSTOM:integrations" || entry.editor === "MULTISELECT";
  const parsed = !listed && (entry.editor === "JSON" || entry.editor.startsWith("CUSTOM:")) ? parseJson(value) : undefined;
  if (parsed && typeof parsed === "object") {
    const count = Array.isArray(parsed) ? parsed.length : Object.keys(parsed as object).length;
    const [one, many] = SUMMARY_NOUNS[entry.key] ?? ["entry", "entries"];
    const first = jsonSummary(value)?.[0];
    return (
      <span className="flex min-w-0 flex-col">
        <span className="text-sm font-medium text-gray-900">{count === 0 ? "None" : `${count} ${count === 1 ? one : many}`}</span>
        {first && count > 0 && <span className="truncate font-mono text-xs text-gray-500">{first[0] ? `${first[0]} → ${first[1]}` : first[1]}</span>}
      </span>
    );
  }
  return (
    <span className="line-clamp-2">
      <ValueSummary editor={entry.editor} settingKey={entry.key} value={value} hasValue={entry.hasValue} secret={false} />
    </span>
  );
}
