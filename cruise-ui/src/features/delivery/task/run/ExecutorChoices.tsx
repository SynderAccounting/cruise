import type { AgentInfo, DeliveryPhase, DeliveryTask, EngineInfo } from "../../api";
import { phaseLabels } from "../../phaseLabels";
import { Tooltip } from "@/shared/ui/Tooltip";
import { executorLabel, phaseRunnerHint, phaseStarted, ranByText } from "../model";

/**
 * Who runs it: per phase an agent may take, who runs it for this task — the project's default, this server, any external
 * agent or a named one — until the phase starts; once it has, who ran it.
 */
export function ExecutorChoices({
  task: t,
  assignablePhases,
  agents,
  engines,
  executorDefaults,
  pending,
  onSetExecutors,
}: {
  task: DeliveryTask;
  assignablePhases: string[];
  agents: AgentInfo[];
  engines: EngineInfo[];
  executorDefaults: Record<string, string>;
  pending: boolean;
  onSetExecutors: (executors: Record<string, string>) => void;
}) {
  const isRunning = t.phaseStatus === "RUNNING";
  return (
    <div>
      <p className="mb-1.5 text-xs font-medium text-muted">Who runs it</p>
      <div className="flex flex-col gap-2">
        {assignablePhases.map((phaseName) => {
          const phase = phaseName as DeliveryPhase;
          const started = phaseStarted(t, phase);
          const locked = started || (t.phase === phase && isRunning);
          const runner = t.phaseRunners[phaseName];
          const defaultExecutor = executorDefaults[phaseName];
          // Once the phase has started there is nothing left to choose: say who has it, from its run.
          if (locked && runner) {
            return (
              <div key={phaseName} className="flex items-center justify-between gap-2 text-[13px] text-muted">
                <span>{phaseLabels[phase]}</span>
                <Tooltip content={phaseRunnerHint(runner, engines)} side="left">
                  <span className="text-right font-medium text-fg-2">{ranByText(runner, agents)}</span>
                </Tooltip>
              </div>
            );
          }
          return (
            <label key={phaseName} className="flex flex-wrap items-center justify-between gap-2 text-[13px] text-muted">
              {phaseLabels[phase]}
              <select
                id={`executor-${phaseName}`}
                className="input h-9 w-auto min-w-0 max-w-full flex-1 py-0 text-[13px] tablet:max-w-[220px]"
                disabled={locked || pending}
                title={
                  locked
                    ? `${phaseLabels[phase]} has already started — the executor is chosen when a phase begins.`
                    : "Default follows Settings → Project → Phase execution. Local keeps this task's phase on this server whatever that says. An agent picks the work up through the agent API on its own machine."
                }
                value={t.phaseExecutors[phaseName] ?? ""}
                onChange={(e) => {
                  const next = { ...t.phaseExecutors };
                  if (e.target.value === "") delete next[phaseName];
                  else next[phaseName] = e.target.value;
                  onSetExecutors(next);
                }}
              >
                <option value="">{defaultExecutor ? `Default — ${executorLabel(defaultExecutor)}` : "Default (global setting)"}</option>
                <option value="local">Local (this server)</option>
                <option value="external">Any external agent</option>
                {/* Named with its owner: the work runs on that person's machine, and its pull request comes from their account. */}
                {agents
                  .filter((a) => a.status === "ACTIVE" && a.phases.includes(phaseName))
                  .map((a) => (
                    <option key={a.id} value={`external:${a.name}`}>{`${a.name} — ${a.ownerEmail}`}</option>
                  ))}
              </select>
            </label>
          );
        })}
      </div>
      <p className="mt-1.5 text-xs text-faint">
        For this task only, and only before the phase starts; once it has, this says who ran it. Phases missing here have no registered agent that serves
        them. Review follows the agent that ran Implement.
      </p>
    </div>
  );
}
