import { forwardRef } from "react";
import { ChevronDown } from "lucide-react";
import type { AgentInfo, DeliveryPhase, DeliveryTask, EngineInfo } from "../../api";
import { phaseLabels } from "../../phaseLabels";
import { phaseStarted } from "../model";
import { ExecutorChoices } from "./ExecutorChoices";
import { RunSkills } from "./RunSkills";
import { openSkillPhases } from "./taskSkills";

/**
 * Run settings: the phases' skills and who runs each phase — open while either can still change something, folded with a
 * word of why once every phase they cover has run.
 */
export const RunSettingsCard = forwardRef<
  HTMLDetailsElement,
  {
    task: DeliveryTask;
    open: boolean;
    onOpenChange: (open: boolean) => void;
    canAssignExecutors: boolean;
    assignablePhases: string[];
    agents: AgentInfo[];
    engines: EngineInfo[];
    executorDefaults: Record<string, string>;
    executorsPending: boolean;
    onSetExecutors: (executors: Record<string, string>) => void;
  }
>(function RunSettingsCard(
  { task: t, open, onOpenChange, canAssignExecutors, assignablePhases, agents, engines, executorDefaults, executorsPending, onSetExecutors },
  ref,
) {
  const executorOpen = canAssignExecutors ? assignablePhases.filter((p) => !phaseStarted(t, p as DeliveryPhase)) : [];
  const changeable = Array.from(new Set<DeliveryPhase>([...openSkillPhases(t), ...executorOpen.map((p) => p as DeliveryPhase)]));
  const summary =
    t.phase === "DONE" || changeable.length === 0
      ? "nothing left to change"
      : `${changeable.map((p) => phaseLabels[p]).join(", ").replace(/, ([^,]*)$/, " and $1")} can still change`;
  return (
    <details
      ref={ref}
      open={open}
      onToggle={(e) => onOpenChange((e.currentTarget as HTMLDetailsElement).open)}
      className="group rounded-xl border border-border bg-surface px-4 py-3"
    >
      <summary className="flex min-h-6 cursor-pointer list-none items-start gap-2 text-sm font-semibold text-fg [&::-webkit-details-marker]:hidden">
        <span className="min-w-0 flex-1">
          <span className="whitespace-nowrap">Run settings</span> <span className="text-[13px] font-normal text-muted">— {summary}</span>
        </span>
        <ChevronDown className="mt-0.5 h-4 w-4 shrink-0 text-faint transition-transform group-open:rotate-180" aria-hidden="true" />
      </summary>
      <div className="mt-3 flex flex-col gap-4">
        <RunSkills task={t} engines={engines} open={open} />
        {canAssignExecutors && assignablePhases.length > 0 && (
          <ExecutorChoices
            task={t}
            assignablePhases={assignablePhases}
            agents={agents}
            engines={engines}
            executorDefaults={executorDefaults}
            pending={executorsPending}
            onSetExecutors={onSetExecutors}
          />
        )}
      </div>
    </details>
  );
});
