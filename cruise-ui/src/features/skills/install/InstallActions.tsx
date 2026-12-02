import { Loader2 } from "lucide-react";
import { DialogActions } from "@/shared/ui/ResponsiveDialog";
import type { InstallFlow } from "./useInstallFlow";

const CANCEL = "rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200";
const PRIMARY =
  "inline-flex items-center justify-center gap-2 rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50";

/**
 * Install skill's buttons, step by step: Cancel and Read — a plugin's marketplace first, then Read plugin; Back and Install —
 * Read again once the source has moved on since it was read; Done. One component for every step, so a button stays the same
 * button as the step moves on.
 */
export function InstallActions({ flow, onClose }: { flow: InstallFlow; onClose: () => void }) {
  const { stage, busy } = flow;
  if (stage.step === "installed") {
    return (
      <DialogActions>
        <button type="button" autoFocus onClick={onClose} className={PRIMARY}>
          Done
        </button>
      </DialogActions>
    );
  }
  if (stage.step === "review") {
    const { blocked, ready } = flow;
    return (
      <DialogActions>
        <button type="button" onClick={flow.back} disabled={busy} className={CANCEL}>
          Back
        </button>
        {flow.moved ? (
          <button type="button" onClick={() => flow.read(stage.source, true)} disabled={busy} className={PRIMARY}>
            {flow.reading && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
            {flow.reading ? "Reading…" : "Read again"}
          </button>
        ) : (
          <button
            type="button"
            onClick={() => flow.runInstall(stage.preview, stage.source)}
            disabled={busy || blocked !== null}
            aria-describedby={blocked ? `${flow.ids}-blocked` : undefined}
            className={PRIMARY}
          >
            {flow.installing && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
            {flow.installing ? "Installing…" : ready === 1 ? "Install 1 skill" : `Install ${ready} skills`}
          </button>
        )}
      </DialogActions>
    );
  }
  return (
    <DialogActions>
      <button type="button" onClick={onClose} className={CANCEL}>
        Cancel
      </button>
      <button type="submit" form={`${flow.ids}-form`} disabled={!flow.canRead} className={PRIMARY}>
        {flow.reading && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
        {flow.readLabel}
      </button>
    </DialogActions>
  );
}
