import { AlertTriangle, Loader2 } from "lucide-react";
import { cn } from "@/shared/ui/utils";

/**
 * The page's pending changes at the foot of the section, kept in view while it scrolls: how many, what they are, Discard
 * and Save changes. A save the server refused says why here, and the changes stay for another try.
 */
export function UnsavedChangesBar({
  lines,
  saving,
  error,
  touch,
  onDiscard,
  onSave,
}: {
  lines: string[];
  saving: boolean;
  error: string | null;
  touch: boolean;
  onDiscard: () => void;
  onSave: () => void;
}) {
  if (lines.length === 0) return null;
  const count = lines.length;
  const summary = lines.slice(0, 2).join(" · ") + (count > 2 ? ` · +${count - 2} more` : "");

  return (
    <div
      role="region"
      aria-label="Unsaved changes"
      className="sticky bottom-4 z-20 mt-6 flex flex-wrap items-center gap-x-4 gap-y-2 rounded-xl bg-fg py-2 pl-4 pr-2 text-surface shadow-xl"
    >
      <span className="h-2 w-2 shrink-0 rounded-full bg-amber-400" aria-hidden="true" />
      <span role="status" className="whitespace-nowrap font-semibold">
        {count === 1 ? "1 unsaved change" : `${count} unsaved changes`}
      </span>
      {!touch && <span className="min-w-0 flex-[1_1_160px] truncate text-xs opacity-75">{summary}</span>}
      <span className="ml-auto flex gap-2">
        <button
          type="button"
          onClick={onDiscard}
          disabled={saving}
          className={cn("rounded-lg border border-current/30 px-3.5 text-sm font-medium disabled:opacity-50", touch ? "h-11" : "h-9")}
        >
          Discard
        </button>
        <button
          type="button"
          onClick={onSave}
          disabled={saving}
          className={cn("inline-flex items-center gap-2 rounded-lg bg-surface px-4 text-sm font-semibold text-fg disabled:opacity-60", touch ? "h-11" : "h-9")}
        >
          {saving && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
          {touch ? "Save" : "Save changes"}
        </button>
      </span>
      {error && (
        <p role="alert" className="flex basis-full items-start gap-2 pb-1 text-xs">
          <AlertTriangle className="mt-px h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span className="whitespace-pre-wrap">{error}</span>
        </p>
      )}
    </div>
  );
}
