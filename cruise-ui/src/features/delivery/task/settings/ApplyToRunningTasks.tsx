import { useState } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { currentProject, useAuth } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { taskSettingsApi, type ApplyScope, type RunningTasksReach } from "./api";
import { useApplyToRunningTasks } from "./hooks";
import { keyName } from "./text";

interface Offer {
  key: string;
  scope: ApplyScope;
  reach: RunningTasksReach;
}

const tasks = (n: number) => `${n} running ${n === 1 ? "task" : "tasks"}`;

/**
 * "Apply to running tasks?" after a save of a kept key in the project's or the organization's settings, which does not
 * reach tasks already running. `offer` asks the server how many would differ and opens the dialog only when some do; a
 * failed question shows nothing, as the save itself went through. Render `dialog` anywhere in the page.
 */
export function useApplyToRunningOffer() {
  const project = useAuth((s) => currentProject(s));
  const addToast = useToast((s) => s.add);
  const apply = useApplyToRunningTasks();
  const [offer, setOffer] = useState<Offer | null>(null);

  const ask = async (key: string, scope: ApplyScope) => {
    try {
      const reach = await taskSettingsApi.reach(key, scope);
      // Only when some task would take it: one that has the key set for itself keeps its own.
      if (reach.differ - reach.setForTask > 0) setOffer({ key, scope, reach });
    } catch {
      // The save went through; a question that cannot be answered is not worth a message of its own.
    }
  };

  const close = () => {
    setOffer(null);
    apply.reset();
  };
  const toApply = offer ? offer.reach.differ - offer.reach.setForTask : 0;
  const whose = offer?.scope === "ORG" ? "the organization" : (project?.name ?? "the project");

  const dialog = offer && (
    <ResponsiveDialog
      title="Apply to running tasks?"
      description={
        <>
          {tasks(offer.reach.differ)} of {whose} keep their own {keyName(offer.key)}. Apply this change to them from their next session?
          {offer.reach.setForTask > 0 && ` ${offer.reach.setForTask} set for the task keep theirs.`}
        </>
      }
      onClose={close}
      alert
    >
      {apply.error && <p className="whitespace-pre-line text-sm text-changed">{apiErrorMessage(apply.error, "Could not apply the change.")}</p>}
      <DialogActions>
        <button type="button" onClick={close} className="rounded-lg bg-surface-2 px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
          Keep theirs
        </button>
        <button
          type="button"
          disabled={apply.isPending || toApply === 0}
          onClick={() =>
            apply.mutate(
              { key: offer.key, scope: offer.scope },
              {
                onSuccess: (done) => {
                  close();
                  addToast({
                    title: "Applied to running tasks",
                    message: `${done.applied} ${done.applied === 1 ? "task" : "tasks"} will use it from their next session.${done.skipped > 0 ? ` ${done.skipped} set for the task kept theirs.` : ""}`,
                    type: "success",
                  });
                },
              },
            )
          }
          className="rounded-lg bg-accent px-4 py-2 text-sm font-medium text-white hover:opacity-90 disabled:opacity-50"
        >
          {apply.isPending ? "Applying…" : `Apply to ${toApply} ${toApply === 1 ? "task" : "tasks"}`}
        </button>
      </DialogActions>
    </ResponsiveDialog>
  );

  return { offer: ask, dialog };
}
