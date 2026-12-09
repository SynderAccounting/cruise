import type { ReactNode } from "react";
import { Tooltip } from "@/shared/ui/Tooltip";
import type { DeliveryPhase } from "../api";
import { phaseHint } from "../phaseHints";

/**
 * [children] — a phase's name under Progress — telling on hover what Cruise does in [phase] and what it needs from you; a phase
 * with no hint is its name alone.
 */
export function PhaseHintTooltip({ phase, children }: { phase: DeliveryPhase; children: ReactNode }) {
  const hint = phaseHint(phase);
  if (!hint) return children;
  return (
    <Tooltip
      side="right"
      content={
        <span className="flex max-w-xs flex-col gap-1 text-left">
          <span>
            <b>Cruise:</b> {hint.cruise}
          </span>
          <span>
            <b>You:</b> {hint.you}
          </span>
        </span>
      }
    >
      {children}
    </Tooltip>
  );
}
