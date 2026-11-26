import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent, type ReactNode } from "react";
import { Building2, Loader2, Pencil, RotateCcw } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { cn } from "@/shared/ui/utils";
import { splitLogins } from "@/features/delivery/githubLogins";
import type { SettingsViewEntry } from "./api";
import { usePutSettingEntry, useResetSettingEntry } from "./hooks";
import { builtInDefault, keyText } from "./fieldMeta";
import { SettingEditor } from "./SettingEditor";
import {
  EMPTY_IS_A_VALUE,
  isOn,
  isSingleField,
  jsonProblem,
  jsonSummary,
  msToMin,
  parseJson,
  prettyJson,
  type RelatedValues,
} from "./values";

/** The chip beside a value: where it comes from. */
export function SourceChip({ kind }: { kind: "project" | "org" | "platform" | "unset" }) {
  switch (kind) {
    case "project":
      return <span className="inline-flex items-center px-2 py-0.5 rounded-full bg-blue-50 text-blue-700 text-xs font-semibold">Project</span>;
    case "org":
      return (
        <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-gray-100 text-gray-700 text-xs font-semibold whitespace-nowrap">
          <Building2 className="w-3 h-3" aria-hidden="true" />
          From organization
        </span>
      );
    case "platform":
      return <span className="inline-flex items-center px-2 py-0.5 rounded-full bg-violet-50 text-violet-700 text-xs font-semibold">Platform</span>;
    case "unset":
      return <span className="inline-flex items-center px-2 py-0.5 rounded-full border border-gray-200 text-gray-500 text-xs font-semibold">Not set</span>;
  }
}

/** What can take the focus in an editor: its first one is where Edit, Set and Override put it. */
const FOCUSABLE = "input:not(:disabled), select:not(:disabled), textarea:not(:disabled), button:not(:disabled)";

/** A stored value as a row shows it without its editor: a secret as Set or Not set, a JSON value as a short list. */
export function ValueSummary({ editor, settingKey, value, hasValue, secret }: {
  editor: string;
  settingKey: string;
  value: string;
  hasValue: boolean;
  secret: boolean;
}): ReactNode {
  if (secret) return <span className="text-sm text-gray-700">{hasValue ? "Set" : "Not set"}</span>;
  if (value === "") return <span className="text-sm italic text-gray-400">Empty</span>;
  if (editor === "TOGGLE") return <span className="text-sm text-gray-900">{value === "true" ? "On" : value === "false" ? "Off" : value}</span>;
  if (editor === "MINUTES_FROM_MS") return <span className="text-sm text-gray-900">{msToMin(value)} min</span>;
  const choice = keyText(settingKey).choices?.find((c) => c.value === value);
  if (choice) return <span className="text-sm text-gray-900">{choice.label}</span>;
  if (editor === "CUSTOM:github-users") return <span className="text-sm text-gray-900">{splitLogins(value).join(", ") || "Nobody"}</span>;
  if (editor === "CUSTOM:integrations") {
    const parsed = parseJson(value);
    if (Array.isArray(parsed)) return <span className="text-sm text-gray-900">{parsed.map(String).join(", ") || "None"}</span>;
  }
  if (editor === "MULTISELECT") {
    const parsed = parseJson(value);
    const options = keyText(settingKey).options ?? [];
    if (Array.isArray(parsed)) {
      const labels = parsed.map((v) => options.find((o) => o.value === String(v))?.label ?? String(v));
      return <span className="text-sm text-gray-900">{labels.join(", ") || "None"}</span>;
    }
  }
  const items = editor === "JSON" || editor.startsWith("CUSTOM:") ? jsonSummary(value) : null;
  if (items && items.length === 1 && items[0][0] === "") return <span className="text-sm text-gray-900">{items[0][1]}</span>;
  if (items) {
    const shown = items.slice(0, 6);
    return (
      <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-0.5 text-[13px] leading-5">
        {shown.map(([name, part], i) => (
          <div key={`${name}-${i}`} className="contents">
            <dt className="text-gray-600 break-all">{name}</dt>
            <dd className="text-gray-900 break-all">{part}</dd>
          </div>
        ))}
        {items.length > shown.length && <dd className="col-span-2 text-gray-500">+{items.length - shown.length} more</dd>}
      </dl>
    );
  }
  return <code className="px-1.5 py-0.5 rounded-md bg-gray-100 font-mono text-[13px] text-gray-900 break-all">{value}</code>;
}

/**
 * One key on the project's settings page: its name and help, its value, where the value comes from, and what may be done
 * with it — Edit, Set, Override, Reset to organization — each saving this key alone. The project's own keys, and its
 * organization's, inherited or overridden, are covered.
 */
export function SettingRow({
  entry,
  organization,
  related,
}: {
  entry: SettingsViewEntry;
  /** The organization's name: an organization's key no project overrides is "Not set in {organization}". */
  organization: string;
  related: RelatedValues;
}) {
  const text = keyText(entry.key);
  const help = text.help ?? entry.description ?? undefined;
  const put = usePutSettingEntry();
  const reset = useResetSettingEntry();
  const [mode, setMode] = useState<"view" | "edit" | "reset">("view");
  const [draft, setDraft] = useState("");
  /** What the editor opened with: Save waits for a change from it. */
  const [opened, setOpened] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const actionRef = useRef<HTMLButtonElement>(null);
  const resetRef = useRef<HTMLButtonElement>(null);
  const formRef = useRef<HTMLFormElement>(null);
  const editorRef = useRef<HTMLDivElement>(null);
  const keepRef = useRef<HTMLButtonElement>(null);
  /** Set when an edit or a reset ends: the button that takes the focus back once the row's actions are on the page again. */
  const refocus = useRef<"action" | "reset" | null>(null);

  /** An organization's key on the project page: the project follows the organization's value until it overrides it. */
  const orgKey = entry.homeLevel === "ORG";
  /** A project's key on the project page whose organization holds a default of it: followed until the project sets its own. */
  const projectDefault = entry.homeLevel === "PROJECT" && (entry.source === "ORG" || entry.inherited !== null);
  const fromOrganization = orgKey || projectDefault;
  const own = entry.source === "PROJECT";
  const secret = entry.encrypted;
  const fieldId = `setting-${entry.key}`;
  const nameId = `${fieldId}-name`;
  // The name labels the editor's field while there is one field to label; a custom editor is named as a group instead.
  const labelled = mode === "edit" && isSingleField(entry.editor);
  const toggle = entry.editor === "TOGGLE";
  // What applies while nothing is stored: the built-in default, where the page knows it.
  const fallback = builtInDefault(entry.key);
  // A switch has no empty state: unless this level holds it as on or off, the state it shows is a choice Save writes.
  const toggleUnheld = toggle && !(own && (entry.value === "true" || entry.value === "false"));
  const changed = draft !== opened || toggleUnheld;

  const chip: "project" | "org" | "unset" = own ? "project" : entry.source === "ORG" || fromOrganization ? "org" : "unset";

  /**
   * What the editor opens with: the value that applies now. A secret is never shown — a new one is typed; a switch is on
   * or off as the server reads it, its default when nothing is stored, off when that is not known; a key nothing stores
   * starts at its built-in default; a connector's JSON is shown indented, as the Sources tab showed it.
   */
  const startingDraft = (): string => {
    if (secret) return "";
    if (toggle) return String(isOn(entry.value, fallback === "true"));
    if (entry.value === null) return fallback ?? "";
    return entry.editor === "JSON" && entry.key.startsWith("sources.") ? prettyJson(entry.value) : entry.value;
  };

  // The editor's first field takes the focus as it opens, the confirmation's Cancel as a reset is asked; as either ends,
  // the button it was opened from — or, when that one is gone, the row's Edit, Set or Override — takes it back.
  useEffect(() => {
    if (mode === "edit") {
      (editorRef.current?.querySelector<HTMLElement>(FOCUSABLE) ?? formRef.current?.querySelector<HTMLElement>(FOCUSABLE))?.focus();
    } else if (mode === "reset") {
      keepRef.current?.focus();
    } else if (refocus.current) {
      const back = refocus.current === "reset" ? (resetRef.current ?? actionRef.current) : actionRef.current;
      refocus.current = null;
      back?.focus();
    }
  }, [mode]);

  /** Back to the row as it shows itself; the focus returns to [to]. */
  const close = (to: "action" | "reset") => {
    refocus.current = to;
    setMode("view");
    setError(null);
  };

  /** Escape ends the edit or the reset, unless a control inside handled it (an open list closes instead). */
  const escape = (e: KeyboardEvent) => {
    if (e.key !== "Escape" || e.defaultPrevented) return;
    e.preventDefault();
    close(mode === "reset" ? "reset" : "action");
  };

  const open = () => {
    setError(null);
    const start = startingDraft();
    setDraft(start);
    setOpened(start);
    setMode("edit");
  };

  const save = (e: FormEvent) => {
    e.preventDefault();
    if (!changed) return;
    // A switch is saved as the state it shows — never empty, which would read as its default whatever the box said.
    if (toggle && draft !== "true" && draft !== "false") {
      setError(`${text.label} is saved on or off.`);
      return;
    }
    // Saved empty, a project's own value would read as the built-in default, not the organization's; and so would every
    // project's, of a default saved empty. Where empty is a value of its own, it may be saved.
    if (draft.trim() === "" && !EMPTY_IS_A_VALUE.has(entry.key) && fromOrganization) {
      setError("Reset to organization instead of saving it empty.");
      return;
    }
    const problem = entry.editor === "JSON" ? jsonProblem(draft) : null;
    if (problem) {
      setError(problem);
      return;
    }
    setError(null);
    put.mutate(
      { key: entry.key, level: "PROJECT", value: draft },
      {
        onSuccess: () => {
          close("action");
          setSaved(true);
          setTimeout(() => setSaved(false), 3000);
        },
        onError: (err) => setError(apiErrorMessage(err, `Could not save ${text.label}.`)),
      },
    );
  };

  /** Reset to organization: the project's own value is deleted. */
  const deleteOwn = () =>
    reset.mutate(
      { key: entry.key, level: "PROJECT" },
      {
        onSuccess: () => {
          close("action");
        },
        onError: (err) => setError(apiErrorMessage(err, `Could not reset ${text.label}.`)),
      },
    );

  // The row's own action — Edit, Set or Override — is one button in one place whatever the row becomes (Set → Edit after
  // a save, Edit → Override after a reset), so the focus handed back to it stays on it while the page reads again.
  const primary = own ? "Edit" : fromOrganization ? "Override" : "Set";
  const overridden = fromOrganization && own;
  const actions: ReactNode =
    orgKey && !entry.overridable ? (
      <span className="text-xs text-gray-500 text-right">Set in organization settings</span>
    ) : (
      <>
        <button
          ref={actionRef}
          type="button"
          onClick={open}
          aria-label={`${primary} ${text.label}`}
          className="inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50 transition-colors whitespace-nowrap"
        >
          {primary === "Edit" && <Pencil className="w-3.5 h-3.5" />}
          {primary}
        </button>
        {overridden ? (
          <button
            ref={resetRef}
            type="button"
            onClick={() => {
              setError(null);
              setMode("reset");
            }}
            aria-label={`Reset ${text.label} to organization`}
            className="inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50 transition-colors whitespace-nowrap"
          >
            <RotateCcw className="w-3.5 h-3.5" />
            Reset to organization
          </button>
        ) : null}
      </>
    );

  const value =
    entry.value === null ? (
      <span className="text-sm text-gray-500">
        {fromOrganization ? `Not set in ${organization}` : "The built-in default applies"}
      </span>
    ) : (
      <ValueSummary editor={entry.editor} settingKey={entry.key} value={entry.value} hasValue={entry.hasValue} secret={secret} />
    );

  return (
    <li
      className={cn(
        "flex flex-wrap items-start gap-x-6 gap-y-3 py-4 pl-[17px] pr-5 border-l-[3px] border-t border-t-gray-100 first:border-t-0 first:rounded-tl-xl last:rounded-bl-xl",
        own ? "border-l-blue-600" : "border-l-transparent",
      )}
    >
      <div className="min-w-0 flex-[1_1_230px]">
        <h4 id={nameId} className="text-sm font-semibold leading-5 text-gray-900">
          {labelled ? <label htmlFor={fieldId}>{text.label}</label> : text.label}
        </h4>
        {help && <div className={cn("mt-0.5 text-[13px] leading-[18px] text-gray-600", mode === "view" && "line-clamp-2")}>{help}</div>}
        <code className="mt-1 block text-[11px] text-gray-400 break-all">{entry.key}</code>
      </div>
      <div className="min-w-0 flex-[1_1_240px]">
        {value}
        {fromOrganization && own && entry.inherited && (
          <p className="mt-1.5 text-xs text-gray-500">
            Organization:{" "}
            {entry.inherited.value === null ? (
              "not set"
            ) : secret ? (
              entry.inherited.hasValue ? "set" : "not set"
            ) : (
              <ValueSummary
                editor={entry.editor}
                settingKey={entry.key}
                value={entry.inherited.value}
                hasValue={entry.inherited.hasValue}
                secret={false}
              />
            )}
          </p>
        )}
        {saved && <p className="mt-1 text-xs text-green-700">Saved</p>}
      </div>
      <div className="flex-[0_0_140px]">
        <SourceChip kind={chip} />
      </div>
      <div className="flex flex-[0_0_196px] flex-wrap items-center justify-end gap-2">{mode === "view" && actions}</div>

      {mode === "reset" && (
        <div onKeyDown={escape} className="basis-full flex flex-wrap items-center gap-3 rounded-lg bg-gray-50 px-4 py-3">
          <p className="text-sm text-gray-700">
            Reset {text.label} to {organization}'s value? This project's own value is deleted.
          </p>
          <button
            type="button"
            onClick={deleteOwn}
            disabled={reset.isPending}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
          >
            {reset.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
            Reset to organization
          </button>
          <button
            ref={keepRef}
            type="button"
            onClick={() => close("reset")}
            className="px-3 py-1.5 text-xs font-medium text-gray-700 bg-surface border border-gray-300 rounded-md hover:bg-gray-50"
          >
            Cancel
          </button>
          {error && <div className="basis-full p-2 bg-red-50 text-red-800 border border-red-200 rounded-md text-xs whitespace-pre-wrap">{error}</div>}
        </div>
      )}

      {mode === "edit" && (
        <form ref={formRef} onSubmit={save} onKeyDown={escape} className="basis-full space-y-3 rounded-lg bg-gray-50 px-4 py-3">
          {own && secret && entry.hasValue && <p className="text-xs text-gray-500">A value is set. Type a new one to replace it.</p>}
          {fromOrganization && !own && (
            <p className="text-xs text-gray-500">Applies to this project only; {organization}'s other projects keep its value.</p>
          )}
          {entry.value === null && !secret && (fallback !== undefined || toggle) && (
            <p className="text-xs text-gray-500">
              {fallback !== undefined ? "Starts at the built-in default." : "Its built-in default is not known here, so this starts at Off."}
            </p>
          )}
          <div ref={editorRef} {...(labelled ? {} : { role: "group", "aria-labelledby": nameId })}>
            <SettingEditor settingKey={entry.key} editor={entry.editor} value={draft} onChange={setDraft} related={related} id={fieldId} />
          </div>
          {error && <div className="p-2 bg-red-50 text-red-800 border border-red-200 rounded-md text-xs whitespace-pre-wrap">{error}</div>}
          <div className="flex items-center gap-2">
            <button
              type="submit"
              disabled={put.isPending || !changed || (secret && draft.trim() === "")}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
            >
              {put.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
              Save
            </button>
            <button
              type="button"
              onClick={() => close("action")}
              className="px-3 py-1.5 text-xs font-medium text-gray-700 bg-surface border border-gray-300 rounded-md hover:bg-gray-50"
            >
              Cancel
            </button>
          </div>
        </form>
      )}
    </li>
  );
}
