import { ENGINE } from "@/features/delivery/engines";
import { phaseLabels } from "@/features/delivery/phaseLabels";
import {
  SKILL_PHASES,
  byPhase,
  type AvailableSkill,
  type ProjectSkills,
  type SkillMapping,
  type SkillMode,
  type SkillPhase,
  type SkillStatus,
} from "./types";

/** The setting that starts a new task with skills on in the phases that have some: shown with the phases' skills. */
export const NEW_TASKS_RUN_WITH_SKILLS = "delivery.new-tasks-run-with-skills";

/** What each phase does, under its name in Phases & skills. */
export const PHASE_WORK: Record<SkillPhase, string> = {
  RESEARCH: "Describes what exists and what the task touches",
  DESIGN: "Proposes the technical solution",
  PLAN: "Turns the design into a plan a reviewer can check",
  IMPLEMENT: "Writes the code, runs the tests, opens the pull requests",
  REVIEW: "Answers the reviewers and fixes what they find",
};

/** How a skill is used, as the pages say it. */
export function modeWord(mode: SkillMode): string {
  return mode === "REQUIRE" ? "required" : "offered";
}

/** A project's mapping as the server holds it. */
export function mappingOf(skills: ProjectSkills): SkillMapping {
  return byPhase((phase) => skills.phases[phase].map(({ skillId, mode }) => ({ skillId, mode })));
}

/** A phase's skills in a form that compares equal whatever their order. */
function phaseKey(list: SkillMapping[SkillPhase]): string {
  return list
    .map((skill) => `${skill.skillId}:${skill.mode}`)
    .sort()
    .join(",");
}

/** Whether [a] and [b] map the same skills, each the same way, to every phase. */
export function sameMapping(a: SkillMapping, b: SkillMapping): boolean {
  return SKILL_PHASES.every((phase) => phaseKey(a[phase]) === phaseKey(b[phase]));
}

/** What the page knows of a skill: from the library, and — once a phase uses it — from that phase's list. */
export interface SkillFact {
  skillId: string;
  name: string;
  collection: string;
  description: string | null;
  status: SkillStatus;
  needsTests: boolean;
  /** Known once a phase uses it: the library's list does not say. */
  hasScripts?: boolean;
}

/** Every skill the page knows of, by its id. */
export function skillFacts(skills: ProjectSkills): Map<string, SkillFact> {
  const facts = new Map<string, SkillFact>();
  for (const { skillId, name, collection, description, status, needsTests } of skills.available) {
    facts.set(skillId, { skillId, name, collection, description, status, needsTests });
  }
  for (const phase of SKILL_PHASES) {
    for (const { skillId, name, collection, description, status, needsTests, hasScripts } of skills.phases[phase]) {
      facts.set(skillId, { skillId, name, collection, description, status, needsTests, hasScripts });
    }
  }
  return facts;
}

/** [mapping] without the skills [facts] no longer knows: gone from the library since it was made. */
export function knownOnly(mapping: SkillMapping, facts: Map<string, SkillFact>): SkillMapping {
  const kept = {} as SkillMapping;
  for (const phase of SKILL_PHASES) kept[phase] = mapping[phase].filter((use) => facts.has(use.skillId));
  return kept;
}

/** The bar's line for each change of [now] from [saved]: "Research: investigate added", "Plan: brainstorming offered → required". */
export function changeLines(saved: SkillMapping, now: SkillMapping, nameOf: (skillId: string) => string): string[] {
  const lines: string[] = [];
  for (const phase of SKILL_PHASES) {
    const label = phaseLabels[phase];
    const before = new Map(saved[phase].map((skill) => [skill.skillId, skill.mode]));
    const after = new Map(now[phase].map((skill) => [skill.skillId, skill.mode]));
    for (const [skillId, mode] of after) {
      const was = before.get(skillId);
      if (was === undefined) lines.push(`${label}: ${nameOf(skillId)} added${mode === "REQUIRE" ? ", required" : ""}`);
      else if (was !== mode) lines.push(`${label}: ${nameOf(skillId)} ${modeWord(was)} → ${modeWord(mode)}`);
    }
    for (const skillId of before.keys()) {
      if (!after.has(skillId)) lines.push(`${label}: ${nameOf(skillId)} removed`);
    }
  }
  return lines;
}

/**
 * [now] with each ready skill of the library offered in the phases the organization's managers suggest for it, where the
 * phase does not have it yet; [added]: how many it adds.
 */
export function withSuggestions(now: SkillMapping, available: readonly AvailableSkill[]): { mapping: SkillMapping; added: number } {
  // One skill of a name per project: its sessions find their skills by name, so a suggestion of a name taken goes unmade.
  const owners = nameOwners(now, available);
  let added = 0;
  const mapping = byPhase((phase) => {
    const list = [...now[phase]];
    for (const skill of available) {
      if (skill.status !== "READY" || !skill.suggestedPhases.includes(phase) || list.some((item) => item.skillId === skill.skillId)) continue;
      const name = skill.name.toLowerCase();
      if ((owners.get(name) ?? skill.skillId) !== skill.skillId) continue;
      owners.set(name, skill.skillId);
      list.push({ skillId: skill.skillId, mode: "OFFER" });
      added += 1;
    }
    return list;
  });
  return { mapping, added };
}

/** The skill [mapping] gives each name to, by the name in lower case: a project's phases get one skill of a name. */
export function nameOwners(mapping: SkillMapping, available: readonly AvailableSkill[]): Map<string, string> {
  const names = new Map(available.map((skill) => [skill.skillId, skill.name.toLowerCase()]));
  const owners = new Map<string, string>();
  for (const phase of SKILL_PHASES) {
    for (const item of mapping[phase]) {
      const name = names.get(item.skillId);
      if (name !== undefined && !owners.has(name)) owners.set(name, item.skillId);
    }
  }
  return owners;
}

/**
 * Whether phase [phase] runs on Claude in [skills]' project — the engine its skills need; a phase whose engine is not named
 * runs on Claude.
 */
export function runsOnClaude(skills: ProjectSkills, phase: SkillPhase): boolean {
  const engine = skills.engines[phase];
  return !engine || engine === ENGINE.claude;
}

/**
 * Why a mapped skill does nothing in its phase now, or null: it is gone from the library, it is not installed, or it needs
 * tests the project's sessions do not run.
 */
export type SkipReason = "GONE" | "NOT_INSTALLED" | "NO_TESTS";

export function skipReason(skill: SkillFact | undefined, runTests: boolean): SkipReason | null {
  if (!skill) return "GONE";
  if (skill.status !== "READY") return "NOT_INSTALLED";
  if (skill.needsTests && !runTests) return "NO_TESTS";
  return null;
}

const SKIPPED: Record<SkipReason, string> = {
  GONE: "Not in the library any more: skipped.",
  NOT_INSTALLED: "Not installed in the library: skipped.",
  NO_TESTS: "Skipped: Run tests in agent sessions is off in this project.",
};

/** [skipReason] as a sentence under the skill. */
export function skippedBecause(skill: SkillFact | undefined, runTests: boolean): string | null {
  const reason = skipReason(skill, runTests);
  return reason && SKIPPED[reason];
}
