import { useEffect, useRef, useState, type FormEvent } from "react";
import { Loader2, Pencil } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { MASKED_VALUE, type SettingsViewRow } from "./api";
import { useUpdateSettings } from "./hooks";
import { SourceChip, ValueSummary } from "./SettingRow";
import { parseJson } from "./values";

/**
 * "Other settings": the rows on a page's level that none of its keys explains — a key the portal does not know, or a
 * known key kept on another level than its own. Shown so that no stored setting is hidden, each changed as it is stored,
 * by its row (`PUT /api/settings/{id}`).
 */
export function OtherSettings({ rows }: { rows: SettingsViewRow[] }) {
  return (
    <section aria-labelledby="settings-section-other">
      <h4 id="settings-section-other" className="mb-1 text-xs font-semibold uppercase tracking-wider text-gray-500">
        Other settings
      </h4>
      <p className="mb-2 text-[13px] text-gray-600">
        Stored on this level, but no setting above explains them — a key the portal does not know, or one kept on another
        level than its own.
      </p>
      <ul aria-label="Other settings" className="bg-surface border border-gray-200 rounded-xl">
        {rows.map((row) => (
          <OtherRow key={row.rowId} row={row} />
        ))}
      </ul>
    </section>
  );
}

function OtherRow({ row }: { row: SettingsViewRow }) {
  const update = useUpdateSettings();
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const editRef = useRef<HTMLButtonElement>(null);
  const formRef = useRef<HTMLFormElement>(null);
  /** Set when an edit ends: the Edit button takes the focus back once it is on the page again. */
  const refocus = useRef(false);
  // The server masks a secret's value even on a row not stored encrypted — a known secret's row kept by hand, say: the
  // mask is never a value to show, to edit or to send back, which would store it as the secret.
  const secret = row.encrypted || row.value === MASKED_VALUE;
  const json = parseJson(row.value) !== undefined && /^[[{]/.test(row.value.trim());
  const fieldId = `setting-row-${row.rowId}`;

  useEffect(() => {
    if (editing) {
      formRef.current?.querySelector<HTMLElement>("input, textarea")?.focus();
    } else if (refocus.current) {
      refocus.current = false;
      editRef.current?.focus();
    }
  }, [editing]);

  const close = () => {
    refocus.current = true;
    setEditing(false);
    setError(null);
  };

  const save = (e: FormEvent) => {
    e.preventDefault();
    if (draft.trim() === MASKED_VALUE) {
      setError("Type the new value: the dots stand for the one stored.");
      return;
    }
    setError(null);
    update.mutate(
      { id: row.rowId, data: { value: draft, description: row.description ?? undefined } },
      {
        onSuccess: () => {
          close();
          setSaved(true);
          setTimeout(() => setSaved(false), 3000);
        },
        onError: (err) => setError(apiErrorMessage(err, `Could not save ${row.key}.`)),
      },
    );
  };

  return (
    <li className="flex flex-wrap items-start gap-x-6 gap-y-3 py-4 pl-[17px] pr-5 border-l-[3px] border-l-transparent border-t border-t-gray-100 first:border-t-0">
      <div className="min-w-0 flex-[1_1_230px]">
        <h5 className="text-sm font-semibold leading-5 text-gray-900 break-all">
          {editing ? <label htmlFor={fieldId}>{row.key}</label> : row.key}
        </h5>
        {row.description && <p className="mt-0.5 text-[13px] leading-[18px] text-gray-600">{row.description}</p>}
      </div>
      <div className="min-w-0 flex-[1_1_240px]">
        <ValueSummary editor={json ? "JSON" : "TEXT"} settingKey={row.key} value={row.value} hasValue={row.hasValue} secret={secret} />
        {saved && <p className="mt-1 text-xs text-green-700">Saved</p>}
      </div>
      {row.level !== "ORG" && (
        <div className="flex-[0_0_140px]">
          <SourceChip kind={row.level === "PLATFORM" ? "platform" : "project"} />
        </div>
      )}
      <div className="flex flex-[0_0_196px] justify-end">
        {!editing && (
          <button
            ref={editRef}
            type="button"
            onClick={() => {
              setDraft(secret ? "" : row.value);
              setError(null);
              setEditing(true);
            }}
            aria-label={`Edit ${row.key}`}
            className="inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50 transition-colors"
          >
            <Pencil className="w-3.5 h-3.5" />
            Edit
          </button>
        )}
      </div>
      {editing && (
        <form
          ref={formRef}
          onSubmit={save}
          onKeyDown={(e) => {
            // A control that handles Escape itself (an open list) marks it handled; any other Escape ends the edit.
            if (e.key === "Escape" && !e.defaultPrevented) {
              e.preventDefault();
              close();
            }
          }}
          className="basis-full space-y-3 rounded-lg bg-gray-50 px-4 py-3"
        >
          {secret ? (
            <input
              id={fieldId}
              type="password"
              autoComplete="new-password"
              value={draft}
              onChange={(e) => setDraft(e.target.value)}
              placeholder={row.hasValue ? "A value is set. Type a new one to replace it." : "Paste the new value"}
              className="input"
            />
          ) : json || row.value.includes("\n") ? (
            <textarea
              id={fieldId}
              value={draft}
              onChange={(e) => setDraft(e.target.value)}
              spellCheck={false}
              rows={Math.min(24, Math.max(4, draft.split("\n").length + 1))}
              className="input font-mono text-xs resize-y"
            />
          ) : (
            <input id={fieldId} type="text" value={draft} onChange={(e) => setDraft(e.target.value)} className="input" />
          )}
          {error && <div className="p-2 bg-red-50 text-red-800 border border-red-200 rounded-md text-xs whitespace-pre-wrap">{error}</div>}
          <div className="flex items-center gap-2">
            <button
              type="submit"
              disabled={update.isPending || (secret && draft.trim() === "")}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
            >
              {update.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
              Save
            </button>
            <button
              type="button"
              onClick={close}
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
