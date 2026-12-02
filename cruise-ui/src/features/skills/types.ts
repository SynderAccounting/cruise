import type { DeliveryPhase } from "@/features/delivery/api";

/**
 * Skills: ready-made know-how a phase's agent session can use. The organization installs them once, a collection at a time —
 * every SKILL.md of a public GitHub repository at the commit read, of a Claude Code plugin from a marketplace, or of an
 * uploaded .zip; each project maps them to its phases, offered or required; a task turns them on phase by phase. Claude
 * sessions only: a phase on another engine runs without them. The types here are the API's, as `api.ts` sends and reads
 * them.
 */

/** The phases a project maps skills to — the ones an agent session runs — in their order. */
export const SKILL_PHASES = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW"] as const satisfies readonly DeliveryPhase[];

export type SkillPhase = (typeof SKILL_PHASES)[number];

export function isSkillPhase(value: string): value is SkillPhase {
  return (SKILL_PHASES as readonly string[]).includes(value);
}

/** A value for each of the phases, made by [make]. */
export function byPhase<T>(make: (phase: SkillPhase) => T): Record<SkillPhase, T> {
  return { RESEARCH: make("RESEARCH"), DESIGN: make("DESIGN"), PLAN: make("PLAN"), IMPLEMENT: make("IMPLEMENT"), REVIEW: make("REVIEW") };
}

/** OFFER: the session uses it when the task fits; REQUIRE: the session is told to use it. */
export type SkillMode = "OFFER" | "REQUIRE";

/**
 * What the organization's managers mark a skill with: it runs tests — a project whose sessions run none skips it — and the
 * phases they suggest for it, where a project's Use suggested phases offers it. A skill is marked with neither until they
 * mark it.
 */
export interface SkillMarks {
  needsTests: boolean;
  suggestedPhases: SkillPhase[];
}

/** A skill's marks as an install sends them: by the skill's name in the source. A skill not listed is marked with neither. */
export interface SkillMark extends SkillMarks {
  skill: string;
}

/** A skill marked with neither. */
export const NO_MARKS: SkillMarks = { needsTests: false, suggestedPhases: [] };

/** READY: installed and usable; FAILED: not installed — its `error` says why. */
export type SkillStatus = "READY" | "FAILED";

/** Where a collection came from: a public GitHub repository, an uploaded .zip, or a Claude Code plugin from a marketplace. */
export type SkillSourceType = "GITHUB" | "ARCHIVE" | "PLUGIN";

// ---- The organization's library (`GET /api/org/skills`) --------------------------------------------------------

/** A project's phase that uses a skill: offered there, or required. */
export interface SkillUse {
  projectId: string;
  /** The project's name. */
  project: string;
  phase: SkillPhase;
  mode: SkillMode;
}

export interface LibrarySkill {
  id: string;
  /** What a session invokes it by: its SKILL.md's name, else its folder's. */
  name: string;
  description: string | null;
  /** It runs a script of its own: an executable file, or a `scripts/` or `bin/` folder. */
  hasScripts: boolean;
  /** Marked as running tests: a project whose sessions run no tests skips it. */
  needsTests: boolean;
  /** The phases the organization's managers suggest for it. */
  suggestedPhases: SkillPhase[];
  status: SkillStatus;
  error: string | null;
  /** The project phases that use it. */
  phases: SkillUse[];
}

export interface SkillCollection {
  id: string;
  name: string;
  sourceType: SkillSourceType;
  /** The repository's address — a plugin's marketplace's; for an archive, the uploaded file's name. */
  sourceUrl: string | null;
  /** A plugin collection's plugin, by its name in the marketplace. */
  pluginName?: string | null;
  /** The commit it was read at: an update is a manager's choice, never automatic. */
  sourceRef: string | null;
  /** Its root has a `setup` script, which Cruise does not run. */
  needsSetup: boolean;
  status: SkillStatus;
  error: string | null;
  /** Who installed it: their email. */
  installedBy: string | null;
  installedAt: string;
  updatedAt: string | null;
  /** Whether every project of the organization may use it; false: only [projects]. */
  allProjects: boolean;
  /** The projects it is for, when not all of them. */
  projects: { id: string; name: string }[];
  /** The bytes its files take of the organization's room for skills. */
  sizeBytes: number;
  /** The commit its source would install now, as Check for updates last read it; null before it is checked, and for an archive. */
  newestCommit: string | null;
  /** When Check for updates last read its source. */
  checkedAt: string | null;
  skills: LibrarySkill[];
}

/** Whether Claude Code is set up for the organization's sessions here: until it is, nothing is read or installed. */
export interface ClaudeReadiness {
  ready: boolean;
  /** Why not, and where to fix it, in one sentence; null while it is ready. */
  problem: string | null;
}

/**
 * The library: the collections in the order they were installed, the room their files take of the organization's, whether
 * Claude Code is set up to read and install skills, and whether sessions run in the session sandbox on this server.
 */
export interface SkillLibrary {
  collections: SkillCollection[];
  usedBytes: number;
  roomBytes: number;
  claude: ClaudeReadiness;
  /** Off: a session can read every collection's files, whichever projects a collection is for. */
  sandboxOn: boolean;
}

/** The projects a collection is for: all of the organization's, or [projectIds] only. */
export interface CollectionAccess {
  allProjects: boolean;
  projectIds: string[];
}

/** What a collection is for unless its managers choose otherwise. */
export const ALL_PROJECTS: CollectionAccess = { allProjects: true, projectIds: [] };

/** Why an install did not happen: the repository has a newer commit than the one its preview read. */
export const SOURCE_CHANGED = "SOURCE_CHANGED";

/** Why a source was not read or installed: Claude Code is not set up for the organization ([ClaudeReadiness]). */
export const CLAUDE_NOT_SET_UP = "CLAUDE_NOT_SET_UP";

// ---- A project's mapping (`GET` and `PUT /api/project/skills`) --------------------------------------------------

/** A skill a project's phase uses. */
export interface PhaseSkill {
  skillId: string;
  name: string;
  /** Its collection's name. */
  collection: string;
  description: string | null;
  mode: SkillMode;
  status: SkillStatus;
  needsTests: boolean;
  hasScripts: boolean;
}

/** A skill of the organization's library, as a project may map it. */
export interface AvailableSkill {
  skillId: string;
  name: string;
  collection: string;
  description: string | null;
  status: SkillStatus;
  /** Marked as running tests: skipped while the project's sessions run none. */
  needsTests: boolean;
  /** The phases the organization's managers suggest for it: Use suggested phases offers it there. */
  suggestedPhases: SkillPhase[];
}

/** A project's skills: what each phase uses, what the library offers, and what decides whether a phase's skills are used. */
export interface ProjectSkills {
  phases: Record<SkillPhase, PhaseSkill[]>;
  available: AvailableSkill[];
  /** Whether the project's sessions run tests: while they do not, a skill that needs tests is skipped. */
  runTests: boolean;
  /** The engine each phase runs on, by its id ([ENGINE]): an engine other than Claude skips the phase's skills. */
  engines: Partial<Record<SkillPhase, string>>;
  /** The server's root project: its sessions use the server's own Claude folder, so they get none of the library's skills. */
  rootProject: boolean;
}

/** A project's mapping as it is saved: per phase, each skill and how it is used. */
export type SkillMapping = Record<SkillPhase, { skillId: string; mode: SkillMode }[]>;
