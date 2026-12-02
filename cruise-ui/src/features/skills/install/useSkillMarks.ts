import { useCallback, useState } from "react";
import type { FoundSkill } from "../sourceTypes";
import { NO_MARKS, type SkillMark, type SkillMarks } from "../types";

/**
 * The marks of the skills a preview found, as Install skill's review step sets them, by the skill's name: they start as the
 * preview has them — none for a new install — and go with the install, each skill that will be installed and is marked
 * with anything. Kept in a Map: the names come from the source read, and one may be a word every plain object answers to
 * ("constructor").
 */
export function useSkillMarks() {
  const [marks, setMarks] = useState<ReadonlyMap<string, SkillMarks>>(() => new Map());

  /** Starts from [skills] as found; [keep]: a skill marked already keeps its marks — the same source read again. */
  const start = useCallback((skills: readonly FoundSkill[], keep: boolean) => {
    setMarks(
      (before) =>
        new Map(
          skills.map((skill) => [skill.name, (keep ? before.get(skill.name) : undefined) ?? { needsTests: skill.needsTests, suggestedPhases: skill.suggestedPhases }]),
        ),
    );
  }, []);

  const of = useCallback((name: string): SkillMarks => marks.get(name) ?? NO_MARKS, [marks]);

  const set = useCallback((name: string, next: SkillMarks) => setMarks((before) => new Map(before).set(name, next)), []);

  /** What the install sends of [skills]: each one it installs that is marked with anything. */
  const sent = (skills: readonly FoundSkill[]): SkillMark[] =>
    skills.flatMap((skill) => {
      const marked = of(skill.name);
      const any = marked.needsTests || marked.suggestedPhases.length > 0;
      return skill.status === "READY" && any ? [{ skill: skill.name, ...marked }] : [];
    });

  return { of, set, start, sent };
}

export type InstallMarks = ReturnType<typeof useSkillMarks>;
