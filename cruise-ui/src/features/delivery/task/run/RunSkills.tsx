import { Link } from "react-router-dom";
import { Sparkles } from "lucide-react";
import type { DeliveryTask, EngineInfo } from "../../api";
import { useSetPhaseSkills } from "../../hooks";
import { useProjectSkills } from "@/features/skills/hooks";
import { SKILL_PHASES } from "@/features/skills/types";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { PhaseSkillsRow } from "./PhaseSkillsRow";
import { phaseSkillsView } from "./taskSkills";
import { useSkillsSettingsLink } from "./useSkillsSettingsLink";

/**
 * The Skills of Run settings: a row per phase a project gives skills to, with its state and the project's skills for it,
 * which the task can change phase by phase until the phase starts. The project's skills are read once the card is [open];
 * a change the server refuses is said in its phase's row.
 */
export function RunSkills({ task: t, engines, open }: { task: DeliveryTask; engines: EngineInfo[]; open: boolean }) {
  const { data, error } = useProjectSkills(open);
  const save = useSetPhaseSkills();
  const settings = useSkillsSettingsLink();
  const touch = useShellMode() === "phone";
  const engineName = (id: string) => engines.find((engine) => engine.id === id)?.displayName ?? id;
  const views = SKILL_PHASES.map((phase) => phaseSkillsView(t, phase, data));
  const none = !!data && SKILL_PHASES.every((phase) => data.phases[phase].length === 0);
  const phasesAndSkills = settings ? (
    <Link to={settings} className="font-medium text-link hover:underline">
      Phases & skills
    </Link>
  ) : (
    "Phases & skills"
  );
  return (
    <div>
      <p className="mb-1 inline-flex items-center gap-1 text-xs font-medium text-muted">
        <Sparkles className="h-3.5 w-3.5 text-purple-500" aria-hidden="true" /> Skills
      </p>
      <p className="text-xs leading-relaxed text-faint">
        {none ? "No phase of this project has skills yet: the project gives them in its " : "Skills come from the project's "}
        {phasesAndSkills}. A phase can change until it starts.
      </p>
      {error && <p className="mt-1.5 whitespace-pre-line text-xs text-red-700">{apiErrorMessage(error, "The project's skills could not be read.")}</p>}
      <ul aria-label="Skills per phase" className="mt-1 divide-y divide-border-soft">
        {views.map((view) => (
          <PhaseSkillsRow
            key={view.phase}
            view={view}
            engineName={engineName}
            refusal={t.actionRefusal ?? null}
            touch={touch}
            busy={save.isPending && save.variables?.phase === view.phase}
            error={save.isError && save.variables?.phase === view.phase ? apiErrorMessage(save.error, "The phase's skills were not changed.") : null}
            onChange={(change, after) => save.mutate({ id: t.id, phase: view.phase, change }, { onSuccess: after })}
          />
        ))}
      </ul>
      <p className="mt-1 text-xs leading-relaxed text-faint">
        A phase on another engine than Claude runs without its skills. What the skills turn up is listed under Insights.
      </p>
    </div>
  );
}
