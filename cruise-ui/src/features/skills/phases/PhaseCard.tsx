import { useEngines } from "@/features/delivery/hooks";
import { phaseLabels } from "@/features/delivery/phaseLabels";
import { PHASE_WORK, runsOnClaude, skippedBecause, type SkillFact } from "../mapping";
import type { AvailableSkill, ProjectSkills, SkillMapping, SkillPhase } from "../types";
import { AddSkillPicker } from "./AddSkillPicker";
import { Note, SettingLink } from "./parts";
import { PhaseSkillRow } from "./PhaseSkillRow";

/** One phase: what it does and the engine it runs on, its skills — each offered or required — and Add a skill. */
export function PhaseCard({
  phase,
  data,
  list,
  before,
  facts,
  ready,
  owners,
  readOnly,
  touch,
  onChange,
}: {
  phase: SkillPhase;
  data: ProjectSkills;
  list: SkillMapping[SkillPhase];
  /** The phase's skills as saved: what changed is marked. */
  before: SkillMapping[SkillPhase];
  facts: Map<string, SkillFact>;
  ready: AvailableSkill[];
  /** The skill the project gives each name to, by the name in lower case. */
  owners: Map<string, string>;
  readOnly: boolean;
  touch: boolean;
  onChange: (list: SkillMapping[SkillPhase]) => void;
}) {
  const { data: engines = [] } = useEngines();
  const label = phaseLabels[phase];
  const claude = runsOnClaude(data, phase);
  const engineId = data.engines[phase];
  const engine = engineId ? (engines.find((item) => item.id === engineId)?.displayName ?? engineId) : "Claude";
  const headingId = `skills-phase-${phase}`;
  const addable = ready.filter((skill) => !list.some((item) => item.skillId === skill.skillId));
  return (
    <section aria-labelledby={headingId} className="rounded-xl border border-gray-200 bg-surface">
      <div className="flex flex-wrap items-start justify-between gap-x-4 gap-y-1 px-[var(--row-px)] pb-2.5 pt-[clamp(10px,var(--row-py),16px)]">
        <div className="min-w-0">
          <h3 id={headingId} className="text-[15px] font-semibold text-gray-900">
            {label}
          </h3>
          <p className="mt-0.5 text-[13px] leading-snug text-gray-600">{PHASE_WORK[phase]}</p>
        </div>
        <span className="text-[13px] text-gray-600">Runs on {engine}</span>
      </div>
      {!claude && (
        <div className="px-[var(--row-px)] pb-3">
          <Note>
            {engine} runs {label} in this project, so its skills are skipped until {label} runs on Claude.{" "}
            <SettingLink field="delivery.models-by-phase">Model per phase</SettingLink>
          </Note>
        </div>
      )}
      {list.length === 0 && <p className="border-t border-gray-100 px-[var(--row-px)] py-3 text-sm text-gray-500">No skills: this phase runs as it always has.</p>}
      {list.map((item) => {
        const fact = facts.get(item.skillId);
        return (
          <PhaseSkillRow
            key={item.skillId}
            mode={item.mode}
            fact={fact}
            was={before.find((other) => other.skillId === item.skillId)?.mode}
            skipped={claude ? skippedBecause(fact, data.runTests) : null}
            phaseLabel={label}
            readOnly={readOnly}
            touch={touch}
            onModeChange={(mode) => onChange(list.map((other) => (other.skillId === item.skillId ? { ...other, mode } : other)))}
            onRemove={() => onChange(list.filter((other) => other.skillId !== item.skillId))}
          />
        );
      })}
      {!readOnly && ready.length > 0 && (
        <div className="border-t border-gray-100 px-[var(--row-px)] py-3">
          {addable.length === 0 ? (
            <p className="text-[13px] text-gray-500">Every ready skill of the library is in this phase.</p>
          ) : (
            <AddSkillPicker label={label} skills={addable} owners={owners} touch={touch} onAdd={(skillId) => onChange([...list, { skillId, mode: "OFFER" }])} />
          )}
        </div>
      )}
    </section>
  );
}
