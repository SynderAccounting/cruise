import { useState, type FormEvent } from "react";
import { Link } from "react-router-dom";
import * as Dialog from "@radix-ui/react-dialog";
import { X } from "lucide-react";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import type { SettingsViewEntry } from "../api";
import { keyText } from "../fieldMeta";
import { SettingEditor } from "../SettingEditor";
import { ValueSummary } from "../SettingRow";
import { EMPTY_IS_A_VALUE, isSingleField, jsonProblem, type RelatedValues } from "../values";
import type { ScopeLabels } from "./sections";
import type { SettingsDraft } from "./useSettingsDraft";

/**
 * The side panel (a bottom sheet on a phone) where a value too big for its row is edited with today's editor — status
 * maps, reviewers per repository, phases per issue type, models per phase, JSON, a secret. Apply puts the new value into
 * the page's changes (nothing is saved until Save changes); Cancel, Esc or a click outside leave it as it was. A value
 * the page does not set yet shows read-only, with Override (or Set for the project) to begin a change.
 */
export function ComplexValuePanel({
  entry,
  draft,
  related,
  organization,
  labels,
  phone,
  onClose,
}: {
  entry: SettingsViewEntry | null;
  draft: SettingsDraft;
  related: RelatedValues;
  organization: string;
  labels: ScopeLabels;
  phone: boolean;
  /** [applied]: the value went into the page's changes; else the panel was cancelled. */
  onClose: (applied: boolean) => void;
}) {
  return (
    <Dialog.Root open={entry !== null} onOpenChange={(open) => !open && onClose(false)}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-40 bg-black/40 dark:bg-black/70" />
        {entry && (
          <Dialog.Content
            aria-describedby={undefined}
            // Back to the row's button that opened the panel: nothing else marks where the person was.
            onCloseAutoFocus={(event) => {
              event.preventDefault();
              document.getElementById(`setting-${entry.key}`)?.focus();
            }}
            className={cn(
              "fixed z-50 flex flex-col bg-surface shadow-xl focus:outline-none",
              phone ? "inset-x-0 bottom-0 max-h-[88dvh] rounded-t-2xl" : "inset-y-0 right-0 w-[520px] max-w-full border-l border-gray-200",
            )}
          >
            <PanelBody
              key={entry.key}
              entry={entry}
              draft={draft}
              related={related}
              organization={organization}
              labels={labels}
              phone={phone}
              onClose={onClose}
            />
          </Dialog.Content>
        )}
      </Dialog.Portal>
    </Dialog.Root>
  );
}

function PanelBody({
  entry,
  draft,
  related,
  organization,
  labels,
  phone,
  onClose,
}: {
  entry: SettingsViewEntry;
  draft: SettingsDraft;
  related: RelatedValues;
  organization: string;
  labels: ScopeLabels;
  phone: boolean;
  onClose: (applied: boolean) => void;
}) {
  const orgSlug = useOrgSlug();
  const text = keyText(entry.key);
  const help = text.help ?? entry.description ?? undefined;
  const state = draft.state(entry);
  const [value, setValue] = useState(state.value);
  const [error, setError] = useState<string | null>(null);
  const fieldId = `panel-${entry.key}`;
  const labelled = isSingleField(entry.editor);

  const apply = (e: FormEvent) => {
    e.preventDefault();
    if (entry.encrypted && value.trim() === "") return setError(`Type the new ${text.label}, or cancel.`);
    if (value.trim() === "" && !EMPTY_IS_A_VALUE.has(entry.key) && state.fromOrganization) return setError("Reset to organization instead of saving it empty.");
    if (value.trim() === "" && !EMPTY_IS_A_VALUE.has(entry.key) && state.added) return setError("Type the value every project starts from, or cancel.");
    const problem = entry.editor === "JSON" ? jsonProblem(value) : null;
    if (problem) return setError(problem);
    draft.setValue(entry, value);
    onClose(true);
  };

  return (
    <>
      {phone && <span aria-hidden="true" className="mx-auto mt-2 h-1 w-10 shrink-0 rounded-full bg-gray-300" />}
      <div className="flex items-start gap-3 border-b border-gray-200 py-4 pl-5 pr-3">
        <div className="flex min-w-0 flex-1 flex-col gap-1.5">
          <Dialog.Title className="text-[17px] font-semibold text-gray-900">{text.label}</Dialog.Title>
          <span className="break-all font-mono text-xs text-gray-500">{entry.key}</span>
          {help && <div className="text-[13px] leading-snug text-gray-600">{help}</div>}
        </div>
        <Dialog.Close aria-label="Close" className="grid h-11 w-11 shrink-0 place-items-center rounded-lg text-gray-600 hover:bg-gray-100 hover:text-gray-900">
          <X className="h-5 w-5" aria-hidden="true" />
        </Dialog.Close>
      </div>

      {state.readOnly || state.locked ? (
        <>
          <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
            <ValueSummary editor={entry.editor} settingKey={entry.key} value={state.value} hasValue={entry.hasValue} secret={entry.encrypted} />
          </div>
          <div className="flex flex-wrap items-center gap-3 border-t border-gray-200 px-5 py-3">
            <p className="min-w-0 flex-[1_1_200px] text-[13px] text-gray-600">
              {state.readOnlyNote
                ? `${state.readOnlyNote}.`
                : state.orgManaged
                ? "Changed by an organization manager."
                : state.readOnly
                ? `Set in ${organization}'s settings; a project may not override it.`
                : state.fromOrganization
                  ? `Follows ${organization}. Override it to change it for ${labels.name} only.`
                  : `Uses the built-in default. Set it to change it for ${labels.name}.`}
            </p>
            {state.readOnly ? (
              labels.orgLink &&
              !state.orgManaged &&
              !state.readOnlyNote && (
                <Link to={orgPath(orgSlug, "settings")} className="text-sm font-medium text-link hover:underline">
                  Organization settings
                </Link>
              )
            ) : (
              <button
                type="button"
                onClick={() => draft.open(entry)}
                className={cn("rounded-lg bg-fg px-4 text-sm font-semibold text-surface", phone ? "h-11" : "h-9")}
              >
                {state.fromOrganization ? `Override for ${labels.name}` : labels.set}
              </button>
            )}
          </div>
        </>
      ) : (
        <form onSubmit={apply} className="flex min-h-0 flex-1 flex-col">
          <div className="min-h-0 flex-1 space-y-3 overflow-y-auto px-5 py-4">
            {entry.encrypted && entry.hasValue && <p className="text-xs text-gray-500">A value is set. Type a new one to replace it.</p>}
            {state.fromOrganization && !state.own && (
              <p className="text-xs text-gray-500">
                Applies to {labels.name} only; {organization}'s other projects keep its value.
              </p>
            )}
            {labelled && (
              <label htmlFor={fieldId} className="sr-only">
                {text.label}
              </label>
            )}
            <div {...(labelled ? {} : { role: "group", "aria-label": text.label })}>
              <SettingEditor settingKey={entry.key} editor={entry.editor} value={value} onChange={setValue} related={related} id={fieldId} />
            </div>
            {error && (
              <p role="alert" className="rounded-md border border-red-200 bg-red-50 p-2 text-xs text-red-800 whitespace-pre-wrap">
                {error}
              </p>
            )}
          </div>
          <div className="flex items-center justify-end gap-2 border-t border-gray-200 px-5 py-3">
            <Dialog.Close
              type="button"
              className={cn("rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-800 hover:bg-gray-50", phone ? "h-11" : "h-9")}
            >
              Cancel
            </Dialog.Close>
            {/* As the row's Save was: nothing to apply until the value differs (a secret until one is typed). */}
            <button
              type="submit"
              disabled={value === state.value}
              className={cn("rounded-lg bg-fg px-4 text-sm font-semibold text-surface disabled:opacity-50", phone ? "h-11" : "h-9")}
            >
              Apply
            </button>
          </div>
        </form>
      )}
    </>
  );
}
