import type { DeliveryTask } from "../../api";
import { ENGINE } from "../../engines";
import { skipReason, type SkipReason } from "@/features/skills/mapping";
import { SKILL_PHASES, type PhaseSkill, type ProjectSkills, type SkillPhase } from "@/features/skills/types";
import { PHASES } from "../model";

/** What of a task decides where its phases stand. */
type StageTask = Pick<DeliveryTask, "phase" | "phaseStatus" | "phases">;

/** What of a task its phases' skills depend on. */
export type SkillsTask = StageTask & Pick<DeliveryTask, "skillPhases" | "skippedSkills" | "phaseRunners">;

/**
 * Where a phase of a task stands for its skills: `done` or `running` — they cannot change any more; `open` — they can, until
 * the phase starts; `skipped` — the task does not run the phase.
 */
export type PhaseStage = "done" | "running" | "open" | "skipped";

export function phaseStage(t: StageTask, phase: SkillPhase): PhaseStage {
  if (!t.phases.includes(phase)) return "skipped";
  const at = PHASES.indexOf(t.phase);
  const index = PHASES.indexOf(phase);
  if (t.phase === "DONE" || index < at) return "done";
  return index === at && t.phaseStatus === "RUNNING" ? "running" : "open";
}

/** The phases whose skills the task can still change. */
export function openSkillPhases(t: StageTask): SkillPhase[] {
  return SKILL_PHASES.filter((phase) => phaseStage(t, phase) === "open");
}

/**
 * Why a skill of a phase does not run for the task: the phase is on another engine than Claude; the project's reason
 * ([SkipReason]); the phase's skills are off for the task; the task turned the skill off. Null: it runs.
 */
export type SkillOff = "ENGINE" | SkipReason | "PHASE_OFF" | "TASK";

/** One phase of a task as its skills go: each of the project's skills for it, and whether it runs. */
export interface PhaseSkillsView {
  phase: SkillPhase;
  stage: PhaseStage;
  /** The task runs the phase with its skills. */
  on: boolean;
  /** Whether the project's skills were read: until they are, the view knows only the task. */
  known: boolean;
  /** The project's skills for the phase, in its order, each with why it does not run. */
  lines: { skill: PhaseSkill; off: SkillOff | null }[];
  /** The engine's id when the phase runs on another than Claude, which skips every skill; null on Claude. */
  otherEngine: string | null;
  /** The offered skills the task turned off that the project still offers the phase. */
  skipped: string[];
  /** How many the project's choice runs, and how many of them run for the task. */
  usable: number;
  runs: number;
  /** The server's root project, which gets none of the organization's skills. */
  root: boolean;
}

/** The engine phase [phase] runs on: once started, the one its local run used; before, the project's for it; null: Claude. */
function engineOf(t: SkillsTask, phase: SkillPhase, stage: PhaseStage, data: ProjectSkills | undefined): string | null {
  const runner = t.phaseRunners[phase];
  if ((stage === "done" || stage === "running") && runner?.executor === "LOCAL" && runner.engine) return runner.engine;
  return data?.engines[phase] ?? null;
}

export function phaseSkillsView(t: SkillsTask, phase: SkillPhase, data: ProjectSkills | undefined): PhaseSkillsView {
  const stage = phaseStage(t, phase);
  const on = t.skillPhases.includes(phase);
  const root = data?.rootProject === true;
  // The root project's sessions get none of the organization's skills, whatever its mapping says.
  const list = root ? [] : (data?.phases[phase] ?? []);
  // Ids of skills the project no longer offers the phase are left out: a required or a removed one cannot be turned off.
  const offered = new Set(list.filter((skill) => skill.mode === "OFFER").map((skill) => skill.skillId));
  const skipped = (t.skippedSkills[phase] ?? []).filter((id) => offered.has(id));
  const engine = engineOf(t, phase, stage, data);
  const otherEngine = engine && engine !== ENGINE.claude ? engine : null;
  const why = (skill: PhaseSkill): SkillOff | null => {
    if (otherEngine) return "ENGINE";
    const reason = skipReason(skill, data?.runTests ?? true);
    if (reason) return reason;
    if (!on) return "PHASE_OFF";
    return skipped.includes(skill.skillId) ? "TASK" : null;
  };
  const lines = list.map((skill) => ({ skill, off: why(skill) }));
  const usable = lines.filter(({ off }) => off === null || off === "PHASE_OFF" || off === "TASK").length;
  const runs = lines.filter(({ off }) => off === null).length;
  return { phase, stage, on, known: data !== undefined, lines, otherEngine, skipped, usable, runs, root };
}

/** How the row says its state: green done, blue running, amber changed for the task, gray as the project chose, faint off. */
export type StateTone = "done" | "running" | "changed" | "plain" | "faint";

const count = (n: number) => (n === 1 ? "1 skill" : `${n} skills`);

/** The line under a phase's name: "Done, with 2 skills", "Running, no skills", "This task only: 1 of 2 skills" … */
export function phaseState(view: PhaseSkillsView, engineName: (id: string) => string): { text: string; tone: StateTone } {
  const ran = (word: string) => (!view.known ? word : view.runs > 0 ? `${word}, with ${count(view.runs)}` : `${word}, no skills`);
  if (view.stage === "skipped") return { text: "This task skips this phase", tone: "faint" };
  if (view.stage === "done") return { text: ran("Done"), tone: "done" };
  if (view.stage === "running") return { text: ran("Running"), tone: "running" };
  if (!view.on) return { text: "Off for this task", tone: "faint" };
  if (!view.known) return { text: "On for this task", tone: "plain" };
  if (view.root) return { text: "Root project: no skills", tone: "faint" };
  if (view.otherEngine) return { text: `Runs on ${engineName(view.otherEngine)}: no skills`, tone: "faint" };
  if (view.skipped.length > 0) return { text: `This task only: ${view.runs} of ${count(view.usable)}`, tone: "changed" };
  return { text: view.usable > 0 ? `Project's choice: ${count(view.usable)}` : "Project's choice: no skills", tone: "plain" };
}

/** The reasons said under a phase's skills, each naming the ones it skips; the phase's skills off is said by its state. */
const OFF_WORDS: Record<Exclude<SkillOff, "ENGINE" | "PHASE_OFF">, string> = {
  NO_TESTS: "Skipped while the project's sessions run no tests",
  NOT_INSTALLED: "Not installed, so skipped",
  GONE: "No longer in the library",
  TASK: "Off for this task",
};

export function offLines(view: PhaseSkillsView, engineName: (id: string) => string): string[] {
  if (view.lines.length === 0) return [];
  if (view.otherEngine) return [`Skipped: ${engineName(view.otherEngine)} runs this phase, and skills work on Claude only.`];
  return (["NO_TESTS", "NOT_INSTALLED", "GONE", "TASK"] as const).flatMap((reason) => {
    const names = view.lines.filter(({ off }) => off === reason).map(({ skill }) => skill.name);
    return names.length > 0 ? [`${OFF_WORDS[reason]}: ${names.join(", ")}.`] : [];
  });
}

/** Whether Change opens the phase's skills: until it starts, while its skills are on, run on Claude and the project has some. */
export function canChoose(view: PhaseSkillsView): boolean {
  return view.stage === "open" && view.on && view.known && !view.otherEngine && view.lines.length > 0;
}

/** Why the task cannot switch a skill of the phase, said under it; for an offered skill it can, null. */
export function fixedBecause(skill: PhaseSkill, off: SkillOff | null): string | null {
  if (off === "NO_TESTS") return "Skipped: the project's sessions run no tests";
  if (off === "NOT_INSTALLED") return "Skipped: not installed in the library";
  if (off === "GONE") return "Skipped: no longer in the library";
  return skill.mode === "REQUIRE" ? "Required by the project" : null;
}

/** The task's turned-off skills of the phase once skill [skillId] is turned on ([on]) or off. */
export function withSkill(view: PhaseSkillsView, skillId: string, on: boolean): string[] {
  return on ? view.skipped.filter((id) => id !== skillId) : [...view.skipped, skillId];
}
