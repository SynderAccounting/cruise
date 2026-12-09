import { useState } from "react";
import { Hand } from "lucide-react";
import type { DeliveryTask, NeedsHumanView } from "../api";
import { NeedsHumanDialog, type NeedsHumanDecision } from "./NeedsHumanDialog";

/** "api #7602", "api", or nothing: what a flag is about. */
function where(flag: NeedsHumanView): string {
  if (!flag.repo) return "";
  return flag.prNumber ? `${flag.repo} #${flag.prNumber}` : flag.repo;
}

/**
 * Above everything else on a task Cruise stopped for a person: why, a line a flag, and the two ways on — Continue with Cruise,
 * or Take over to carry on by hand. While it stands, the autopilot and Cruise's own work on the pull requests wait.
 */
export function NeedsHumanBanner({ task }: { task: DeliveryTask }) {
  const [deciding, setDeciding] = useState<NeedsHumanDecision | null>(null);
  const flags = task.needsHuman ?? [];
  if (flags.length === 0 || task.phase === "DONE") return null;
  // Take over closes the task in Cruise: whoever may not close it at this phase sees the button inert, with why.
  const mayTakeOver = task.canClose !== false;
  return (
    <section aria-labelledby="needs-human-title" className="rounded-xl border border-changed-border bg-changed-soft p-4">
      <h2 id="needs-human-title" className="mb-1 inline-flex items-center gap-1.5 text-[15px] font-semibold text-fg">
        <Hand className="h-4 w-4 text-changed" aria-hidden="true" /> Cruise stopped: this task needs a person
      </h2>
      <p className="mb-3 text-[13px] text-fg-2">The autopilot and Cruise's own work on the pull requests wait until you decide.</p>
      <ul className="mb-3 space-y-2">
        {flags.map((flag) => (
          <li key={flag.id} className="rounded-lg border border-border-soft bg-surface p-3 text-[13px]">
            <p className="font-semibold text-fg">
              {flag.title}
              {where(flag) && <span className="font-normal text-fg-2"> · {where(flag)}</span>}
            </p>
            <p className="mt-0.5 whitespace-pre-line text-fg-2 [overflow-wrap:anywhere]">{flag.detail}</p>
            <p className="mt-1 text-[12px] text-faint">
              Raised by {flag.raisedBy}
              {flag.raisedAt && <> · {new Date(flag.raisedAt).toLocaleString()}</>}
            </p>
          </li>
        ))}
      </ul>
      <div className="flex flex-wrap gap-2">
        <button
          type="button"
          onClick={() => setDeciding("continue")}
          className="rounded-lg bg-blue-600 px-3 py-1.5 text-[13px] font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500"
        >
          Continue with Cruise…
        </button>
        <button
          type="button"
          onClick={() => setDeciding("take-over")}
          disabled={!mayTakeOver}
          aria-describedby={mayTakeOver ? undefined : "needs-human-take-over-why"}
          className="rounded-lg border border-border-strong bg-surface px-3 py-1.5 text-[13px] font-medium text-fg-2 hover:bg-surface-2 disabled:cursor-not-allowed disabled:opacity-50"
        >
          Take over…
        </button>
      </div>
      {!mayTakeOver && (
        <p id="needs-human-take-over-why" className="mt-2 text-[12px] text-fg-2">
          Taking over closes the task in Cruise, and you may not close it at this phase: who may is set in Project settings → Tasks.
        </p>
      )}
      {deciding && <NeedsHumanDialog task={task} decision={deciding} onClose={() => setDeciding(null)} />}
    </section>
  );
}
