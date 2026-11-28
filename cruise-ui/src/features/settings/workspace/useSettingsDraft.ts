import { useCallback, useMemo, useState } from "react";
import type { SettingChange, SettingsView, SettingsViewEntry } from "../api";
import { builtInDefault, keyText } from "../fieldMeta";
import { EMPTY_IS_A_VALUE, isOn, jsonProblem, msToMin, prettyJson } from "../values";

/** What a field of the page is, for this page and this draft. */
export interface FieldState {
  /** The value its control shows: the draft's, a pending reset's organization value, else what applies now. */
  value: string;
  /** Set on this page's level. */
  own: boolean;
  /** Its value comes from the organization until this page sets one: an organization's key, or a project key it holds a default of. */
  fromOrganization: boolean;
  /** An organization's key a project may not override: shown, edited in organization settings. */
  readOnly: boolean;
  /** Read-only because only an organization manager changes it here (a Project Manager's or Lead's page). */
  orgManaged: boolean;
  /** What a field says beside its value when nothing on the page changes for this person — a demo account's page. */
  readOnlyNote?: string;
  /** Not set here and not opened for a change yet: Override (or Set) comes first. */
  locked: boolean;
  /** Opened with Override or Set and not saved yet. */
  overriding: boolean;
  /** Has a change waiting for Save changes. */
  dirty: boolean;
  resetPending: boolean;
  /** Reset to organization is possible: the page's own value of an organization's key or default — or, on the organization's
   *  page, one of its defaults for projects, which is removed. */
  canReset: boolean;
  /** Added under Add default on the organization's page: a change even while it keeps the built-in value. */
  added: boolean;
  /** The value before this draft, as its badge says "was …". */
  before: string;
  error?: string;
}

/**
 * The settings page's pending changes: values typed or picked, Overrides opened and Resets asked, kept until
 * Save changes sends them in one request or Discard drops them. Moving between sections keeps them. The rules are the
 * ones each row enforced on its own before: a switch is saved on or off, a value over the organization's is not saved
 * empty (Reset instead), a JSON value must parse, and Reset to organization exists only where the organization has one.
 * With [readOnlyNote] — a demo account's page — every field is shown read-only and says so.
 */
export function useSettingsDraft(
  view: SettingsView | undefined,
  orgManaged?: (entry: SettingsViewEntry) => boolean,
  readOnlyNote?: string | null,
) {
  const [edits, setEdits] = useState<Record<string, string>>({});
  const [resets, setResets] = useState<Record<string, true>>({});
  const [opened, setOpened] = useState<Record<string, true>>({});
  const [pinned, setPinned] = useState<Record<string, true>>({});
  const [errors, setErrors] = useState<Record<string, string>>({});
  const page = view?.page ?? "PROJECT";

  const facts = useCallback(
    (entry: SettingsViewEntry) => {
      const orgKey = page === "PROJECT" && entry.homeLevel === "ORG";
      const projectDefault = page === "PROJECT" && entry.homeLevel === "PROJECT" && (entry.source === "ORG" || entry.inherited !== null);
      const own = entry.source === page;
      // The organization's page holds its projects' defaults too: one of its own is removed rather than reset.
      const removable = page === "ORG" && entry.homeLevel === "PROJECT" && own;
      const managedElsewhere = orgManaged?.(entry) ?? false;
      const readOnly = !!readOnlyNote || (orgKey && !entry.overridable) || managedElsewhere;
      return { orgKey, fromOrganization: orgKey || projectDefault, own, removable, readOnly, managedElsewhere };
    },
    [page, orgManaged, readOnlyNote],
  );

  /** The value a field starts from: what applies now, as its editor takes it. */
  const start = useCallback(
    (entry: SettingsViewEntry): string => {
      if (entry.encrypted) return "";
      const fallback = builtInDefault(entry.key);
      if (entry.editor === "TOGGLE") return String(isOn(entry.value, fallback === "true"));
      // Not set anywhere: the value the server uses, when the page knows it (a default added starts from it, too).
      if (entry.value === null) return fallback ?? "";
      return entry.editor === "JSON" && entry.key.startsWith("sources.") ? prettyJson(entry.value) : entry.value;
    },
    [],
  );

  const state = useCallback(
    (entry: SettingsViewEntry): FieldState => {
      const { fromOrganization, own, removable, readOnly, managedElsewhere } = facts(entry);
      const resetPending = resets[entry.key] === true;
      const edited = Object.prototype.hasOwnProperty.call(edits, entry.key);
      const before = start(entry);
      // What applies once the reset is saved: the organization's value, or — a default removed — the server's own.
      const after = entry.inherited?.value ?? (removable ? (builtInDefault(entry.key) ?? "") : "");
      const value = resetPending ? (entry.encrypted ? "" : after) : edited ? edits[entry.key] : before;
      const dirty = edited || resetPending;
      const overriding = opened[entry.key] === true && !own;
      return {
        value,
        own,
        fromOrganization,
        readOnly,
        orgManaged: managedElsewhere,
        readOnlyNote: readOnlyNote ?? undefined,
        locked: !own && !overriding && !dirty && !readOnly,
        overriding,
        dirty,
        resetPending,
        canReset: !readOnlyNote && !managedElsewhere && ((own && fromOrganization) || removable),
        added: pinned[entry.key] === true,
        before,
        error: errors[entry.key],
      };
    },
    [edits, resets, opened, pinned, errors, facts, start, readOnlyNote],
  );

  const clearError = (key: string) =>
    setErrors((current) => {
      if (!(key in current)) return current;
      const next = { ...current };
      delete next[key];
      return next;
    });

  /**
   * A new value for [entry]; back at its starting value, the change goes — but a switch opened with Set keeps its state, and
   * so does a default added under Add default.
   */
  const setValue = useCallback(
    (entry: SettingsViewEntry, value: string) => {
      const { own } = facts(entry);
      const hold = (entry.editor === "TOGGLE" && !own) || pinned[entry.key] === true;
      setEdits((current) => {
        const next = { ...current };
        if (value === start(entry) && !hold) delete next[entry.key];
        else next[entry.key] = value;
        return next;
      });
      setResets((current) => {
        if (!current[entry.key]) return current;
        const next = { ...current };
        delete next[entry.key];
        return next;
      });
      clearError(entry.key);
    },
    [facts, start, pinned],
  );

  /**
   * Override (an organization's value) or Set (a built-in default): the field opens for a value of this page's own. [pin]:
   * added under Add default, so its value — the built-in one too — is a change from the start.
   */
  const open = useCallback(
    (entry: SettingsViewEntry, pin = false) => {
      setOpened((current) => ({ ...current, [entry.key]: true }));
      if (pin) setPinned((current) => ({ ...current, [entry.key]: true }));
      // A switch shows a state either way: opened, that state becomes this page's choice until it is changed or cancelled.
      if (pin || entry.editor === "TOGGLE") setEdits((current) => ({ ...current, [entry.key]: start(entry) }));
    },
    [start],
  );

  const cancelOpen = useCallback((entry: SettingsViewEntry) => {
    const drop = (current: Record<string, true>) => {
      if (!current[entry.key]) return current;
      const next = { ...current };
      delete next[entry.key];
      return next;
    };
    setOpened(drop);
    setPinned(drop);
    setEdits((current) => {
      const next = { ...current };
      delete next[entry.key];
      return next;
    });
    clearError(entry.key);
  }, []);

  const reset = useCallback((entry: SettingsViewEntry) => {
    setResets((current) => ({ ...current, [entry.key]: true }));
    setEdits((current) => {
      const next = { ...current };
      delete next[entry.key];
      return next;
    });
    clearError(entry.key);
  }, []);

  const undoReset = useCallback((entry: SettingsViewEntry) => {
    setResets((current) => {
      const next = { ...current };
      delete next[entry.key];
      return next;
    });
  }, []);

  const discard = useCallback(() => {
    setEdits({});
    setResets({});
    setOpened({});
    setPinned({});
    setErrors({});
  }, []);

  const entryOf = useCallback((key: string) => view?.entries.find((entry) => entry.key === key), [view]);

  /** The changes in the order of the page, each with its line for the bar ("Approval threshold: 1 → 2"). */
  const changes = useMemo(() => {
    const organization = view?.organization?.name ?? "the organization";
    const list: { change: SettingChange; line: string }[] = [];
    for (const entry of view?.entries ?? []) {
      const label = keyText(entry.key).label;
      if (resets[entry.key]) {
        const line = facts(entry).removable ? `${label}: default removed` : `${label}: reset to ${organization}`;
        list.push({ change: { key: entry.key, reset: true }, line });
      } else if (Object.prototype.hasOwnProperty.call(edits, entry.key)) {
        const was = shortValue(entry, start(entry));
        const now = shortValue(entry, edits[entry.key]);
        const line = entry.encrypted
          ? `${label}: replaced`
          : pinned[entry.key]
            ? `${label}: new default ${now}`
            : // A value said only as "edited" (JSON, a custom editor's) is said once.
              was === "edited" && now === "edited"
              ? `${label}: edited`
              : `${label}: ${was} → ${now}`;
        list.push({ change: { key: entry.key, value: edits[entry.key] }, line });
      }
    }
    return list;
  }, [view, edits, resets, pinned, start, facts]);

  /** Checks every change before it is sent; the problems land on their fields. Returns the keys that failed, in page order. */
  const validate = useCallback((): string[] => {
    const found: Record<string, string> = {};
    for (const [key, value] of Object.entries(edits)) {
      const entry = entryOf(key);
      if (!entry) continue;
      const label = keyText(key).label;
      if (entry.editor === "TOGGLE" && value !== "true" && value !== "false") found[key] = `${label} is saved on or off.`;
      else if (entry.encrypted && value.trim() === "") found[key] = `Type the new ${label}, or cancel.`;
      else if (pinned[key] && value.trim() === "" && !EMPTY_IS_A_VALUE.has(key)) found[key] = "Type the value every project starts from, or cancel.";
      else if (value.trim() === "" && !EMPTY_IS_A_VALUE.has(key) && facts(entry).fromOrganization)
        found[key] = "Reset to organization instead of saving it empty.";
      else if (entry.editor === "JSON") {
        const problem = jsonProblem(value);
        if (problem) found[key] = problem;
      }
    }
    setErrors(found);
    return (view?.entries ?? []).map((entry) => entry.key).filter((key) => key in found);
  }, [view, edits, pinned, entryOf, facts]);

  return {
    state,
    setValue,
    open,
    cancelOpen,
    reset,
    undoReset,
    discard,
    validate,
    changes,
    count: changes.length,
    isDirty: changes.length > 0,
    setErrors,
    /** The keys with a change waiting: a section with one gets a dot in the navigation. */
    dirtyKeys: new Set(changes.map((item) => item.change.key)),
    /** Why nothing on the page changes (a demo account's page); undefined where it may. */
    readOnlyNote: readOnlyNote ?? undefined,
  };
}

export type SettingsDraft = ReturnType<typeof useSettingsDraft>;

/** A value the way the bar and a badge say it: On/Off, a choice's label, minutes, "edited" for JSON, else the text, cut short. */
export function shortValue(entry: SettingsViewEntry, value: string): string {
  if (entry.encrypted) return value ? "set" : "not set";
  if (entry.editor === "TOGGLE") return value === "true" ? "on" : "off";
  if (entry.editor === "MINUTES_FROM_MS") return `${msToMin(value)} min`;
  const choice = keyText(entry.key).choices?.find((c) => c.value === value);
  if (choice) return choice.label;
  if (entry.editor === "JSON" || entry.editor === "MULTISELECT" || entry.editor.startsWith("CUSTOM:")) return "edited";
  if (value === "") return "empty";
  return value.length > 24 ? `${value.slice(0, 23)}…` : value;
}
