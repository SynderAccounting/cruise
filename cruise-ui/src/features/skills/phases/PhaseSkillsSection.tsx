import type { ReactNode } from "react";
import { ViewStatus } from "@/features/settings/ViewStatus";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { NEW_TASKS_RUN_WITH_SKILLS, nameOwners } from "../mapping";
import { SKILL_PHASES, type SkillMapping, type SkillPhase } from "../types";
import type { PhaseSkillsDraft } from "../usePhaseSkillsDraft";
import { InstallLink, Note, SettingLink } from "./parts";
import { PhaseCard } from "./PhaseCard";
import { PhaseSkillsToolbar } from "./PhaseSkillsToolbar";

/**
 * Project settings → Phases & skills: per phase, the skills of the organization's library its sessions get — each offered
 * (the agent uses it when the task fits) or required — with Add a skill (the library's ready skills), Remove, and Use
 * suggested phases, which offers each skill where the organization's managers suggest it. A phase says when its skills are
 * skipped: it runs on another engine than Claude, or a skill needs tests the project's sessions do not run. A change waits
 * for the page's Save changes with the rest. [toggle] is the New tasks run with skills row, when the page files it here; filed
 * in another section ([toggleOnPage]), the section links to it. [readOnly]: the person only looks (a demo account).
 */
export function PhaseSkillsSection({
  draft,
  toggle,
  toggleOnPage,
  readOnly,
}: {
  draft: PhaseSkillsDraft;
  toggle: ReactNode;
  /** The page has the New tasks run with skills setting, here or in another section. */
  toggleOnPage: boolean;
  readOnly: boolean;
}) {
  const touch = useShellMode() === "phone";
  const { data, saved, mapping, facts, query } = draft;
  const head = (
    <>
      {toggle && <div className="rounded-xl border border-gray-200 bg-surface">{toggle}</div>}
      {!toggle && toggleOnPage && (
        <p className="text-[13px] text-gray-600">
          Whether a new task starts with these skills on: <SettingLink field={NEW_TASKS_RUN_WITH_SKILLS}>New tasks run with skills</SettingLink>.
        </p>
      )}
    </>
  );
  if (!data || !saved || !mapping) {
    return (
      <>
        {head}
        <ViewStatus error={query.error} retry={() => void query.refetch()} what="the project's skills" />
      </>
    );
  }

  const ready = data.available.filter((skill) => skill.status === "READY");
  // The project's sessions find their skills by name: each name is given to one skill, whichever collection holds it.
  const owners = nameOwners(mapping, data.available);
  const setPhase = (phase: SkillPhase, list: SkillMapping[SkillPhase]) => draft.set({ ...mapping, [phase]: list });

  return (
    <div className="flex flex-col gap-[clamp(12px,calc(var(--row-py)*1.4),20px)]">
      {head}
      {!readOnly && ready.length > 0 && <PhaseSkillsToolbar mapping={mapping} available={data.available} touch={touch} onChange={draft.set} />}
      {data.rootProject && (
        <Note>
          This is the server's root project: its sessions use the server's own Claude folder, so they get none of the organization's skills, and its new
          tasks start with Skills off. A project of its own folder gets them.
        </Note>
      )}
      {!data.runTests && (
        <Note>
          Run tests in agent sessions is off in this project: a skill that needs tests is skipped, and its sessions do not get it.{" "}
          <SettingLink field="delivery.run-tests-in-sessions">Run tests in agent sessions</SettingLink>
        </Note>
      )}
      {ready.length === 0 && (
        <Note tone="gray">
          The organization's library has no skill ready yet. <InstallLink fallback="Its managers install skills in Organization settings, under Skills." />
        </Note>
      )}
      {SKILL_PHASES.map((phase) => (
        <PhaseCard
          key={phase}
          phase={phase}
          data={data}
          list={mapping[phase]}
          before={saved[phase]}
          facts={facts}
          ready={ready}
          owners={owners}
          readOnly={readOnly}
          touch={touch}
          onChange={(list) => setPhase(phase, list)}
        />
      ))}
    </div>
  );
}
