import { useId } from "react";
import { Loader2 } from "lucide-react";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { fromSource } from "../library";
import type { SkillCollection } from "../types";
import { UpdateChanges } from "./UpdateChanges";
import type { UpdateFlow } from "./useUpdateFlow";

const CANCEL = "rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200 disabled:opacity-50";
const PRIMARY =
  "inline-flex items-center justify-center gap-2 rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50";

/**
 * Update [collection]? Opened by its card's Update or a new .zip ([update]), it reads the source as the update would and
 * shows what changes ([UpdateChanges]); Update applies exactly what was read, and is off, saying why, while the files would
 * not fit. Refused because the source has moved on since, it offers Read again; any refusal is shown in place, as the
 * server words it — so the dialog stays open while the update runs: Cancel cancels no update the server has started.
 */
export function UpdatePreviewDialog({ collection, update }: { collection: SkillCollection; update: UpdateFlow }) {
  const blockedId = useId();
  const { open, preview, reading, updating, error, moved } = update;
  if (!open) return null;
  const what = open.file ? open.file.name : "its source";
  const blocked = preview?.roomProblem ?? null;
  return (
    <ResponsiveDialog
      title={`Update ${collection.name}`}
      width={600}
      returnFocus={open.from}
      onClose={update.close}
      holdOpen={updating ? "Wait for the update to finish" : null}
      footer={
        <DialogActions>
          <button type="button" onClick={update.close} disabled={updating} className={CANCEL}>
            Cancel
          </button>
          {moved ? (
            <button type="button" onClick={update.readAgain} disabled={reading} className={PRIMARY}>
              {reading && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
              {reading ? "Reading…" : "Read again"}
            </button>
          ) : (
            <button
              type="button"
              onClick={update.apply}
              disabled={!preview || reading || updating || blocked !== null}
              aria-describedby={blocked ? blockedId : undefined}
              className={PRIMARY}
            >
              {updating && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
              {updating ? "Updating…" : "Update"}
            </button>
          )}
        </DialogActions>
      }
    >
      {reading && (
        <p role="status" className="flex items-center gap-2 text-sm text-gray-600">
          <Loader2 className="h-4 w-4 shrink-0 animate-spin" aria-hidden="true" />
          Cruise is reading {what} as the update would{fromSource(collection) ? ", at its newest commit" : ""}. Nothing changes yet.
        </p>
      )}
      {preview && !reading && <UpdateChanges collection={collection} preview={preview} file={open.file} blockedId={blockedId} />}
      {updating && (
        <p role="status" className="text-[13px] text-gray-600">
          Cruise is reading {what} again to update it.
        </p>
      )}
      {error && (
        <p role="alert" className="whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {error}
        </p>
      )}
    </ResponsiveDialog>
  );
}
