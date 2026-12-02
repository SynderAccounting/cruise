import type { SkillLibrary, SkillPhase, SkillSourceType, SkillStatus } from "./types";

/**
 * What a source holds, read as an install or an update would read it, before anything changes: the API's types, as
 * `api.ts` reads them.
 */

/** A skill a preview found, as it would be installed. */
export interface FoundSkill {
  name: string;
  description: string | null;
  /** Its folder in the source; empty for the source's root. */
  path: string;
  hasScripts: boolean;
  needsTests: boolean;
  /** FAILED: it would not be installed — its `error` says why. */
  status: SkillStatus;
  error: string | null;
  /** The phases suggested for it: none for a new install, a kept skill's own in an update. */
  suggestedPhases: SkillPhase[];
}

/** What a repository or an archive holds, read as an install reads it; nothing is installed. */
export interface SkillPreview {
  /** The collection's name unless one is typed: the repository's, or "Your own". */
  name: string;
  sourceType: SkillSourceType;
  sourceUrl: string | null;
  /** The commit read: the install asks for it, and is refused when the repository has moved on since. */
  sourceRef: string | null;
  needsSetup: boolean;
  /** The bytes its files would take. */
  sizeBytes: number;
  /** Why they would not fit the organization's room for skills; null when they would. */
  roomProblem: string | null;
  skills: FoundSkill[];
  /** A plugin's: what it holds besides its skills, which is not installed. */
  leftOut?: LeftOut | null;
}

/** What a plugin holds besides its skills: Cruise neither installs nor runs any of it. */
export interface LeftOut {
  commands: number;
  agents: number;
  hooks: boolean;
  mcpServers: number;
  /** The rest, in words: "LSP servers", "output styles"… */
  other: string[];
}

/** A plugin a marketplace lists, and whether Cruise can install it — why not, when it cannot. */
export interface MarketplacePlugin {
  name: string;
  description: string | null;
  version?: string | null;
  /** Where its files are, in plain words: "in this repository: plugins/x", "github.com/owner/repo". */
  source: string;
  installable: boolean;
  reason?: string | null;
}

/** A Claude Code marketplace, read from its repository's `.claude-plugin/marketplace.json`; nothing is installed. */
export interface Marketplace {
  /** Its address as the server keeps it. */
  url: string;
  name: string;
  /** The commit it was read at. */
  commit: string;
  plugins: MarketplacePlugin[];
}

/** A project's phase that loses a skill an update removes: the update drops the phase's use of it. */
export interface LostUse {
  /** The project's name. */
  project: string;
  phase: SkillPhase;
  /** The removed skill's name. */
  skill: string;
}

/**
 * What an update would make of a collection, its source read as the update reads it; nothing changes: the commit read — the
 * update asks for it, null for an archive — the skills found, a kept one with its marks, the names of those added, removed
 * and kept, the project phases that lose a removed skill, and the room its files would take, and why they would not fit.
 */
export interface UpdatePreview {
  commit: string | null;
  skills: FoundSkill[];
  added: string[];
  removed: string[];
  kept: string[];
  losing: LostUse[];
  sizeBytes: number;
  roomProblem: string | null;
}

/** A collection Check for updates could not read, and why. */
export interface CheckProblem {
  collectionId: string;
  reason: string;
}

/** What Check for updates answers: the library with each collection's newest commit, and the collections it could not read. */
export interface UpdateCheck {
  library: SkillLibrary;
  problems: CheckProblem[];
}
