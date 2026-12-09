import { Suspense, useState } from "react";
import { BookOpen } from "lucide-react";
import { lazyPage } from "@/app/lazyPage";
import { ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import type { DeliveryPhase } from "../api";
import { phaseHint } from "../phaseHints";
import { phaseLabels } from "../phaseLabels";

const DeliveryGuide = lazyPage(() => import("../DeliveryGuide").then((m) => m.DeliveryGuide));

/**
 * What a phase is, opened from the ⓘ beside "Now": what Cruise does in it, what it needs from you, the phase after it — and the
 * guide, which this window turns into. A window on a computer, a sheet on a phone.
 */
export function PhaseHintDialog({ phase, next, qa, onClose }: { phase: DeliveryPhase; next: DeliveryPhase | null; qa: boolean; onClose: () => void }) {
  const [guide, setGuide] = useState(false);
  const hint = phaseHint(phase);
  if (guide) {
    return (
      <Suspense fallback={null}>
        <DeliveryGuide qa={qa} onClose={onClose} />
      </Suspense>
    );
  }
  if (!hint) return null;
  return (
    <ResponsiveDialog title={`In ${phaseLabels[phase]}`} description="What Cruise does in this phase, and what it needs from you." onClose={onClose}>
      <dl className="flex flex-col gap-3 text-sm">
        <div>
          <dt className="text-xs font-bold uppercase tracking-wider text-muted">Cruise does</dt>
          <dd className="mt-1 text-fg-2">{hint.cruise}</dd>
        </div>
        <div>
          <dt className="text-xs font-bold uppercase tracking-wider text-muted">You do</dt>
          <dd className="mt-1 text-fg">{hint.you}</dd>
        </div>
        {next && (
          <div>
            <dt className="text-xs font-bold uppercase tracking-wider text-muted">Next</dt>
            <dd className="mt-1 text-fg-2">{phaseLabels[next]}</dd>
          </div>
        )}
      </dl>
      <button type="button" onClick={() => setGuide(true)} className="inline-flex min-h-8 items-center gap-1.5 self-start text-sm font-medium text-link hover:underline">
        <BookOpen className="h-4 w-4" aria-hidden="true" />
        Open the guide
      </button>
    </ResponsiveDialog>
  );
}
