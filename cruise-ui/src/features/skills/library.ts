import { phaseLabel } from "@/features/delivery/phaseLabels";
import type { LeftOut } from "./sourceTypes";
import { SKILL_PHASES, type SkillCollection, type SkillLibrary, type SkillPhase, type SkillUse } from "./types";

/** The largest .zip the server takes. */
export const MAX_ARCHIVE_MB = 50;

/** The longest name a collection may have. */
export const MAX_COLLECTION_NAME = 80;

/** What an uploaded collection is called until it is named. */
export const ARCHIVE_NAME = "Your own";

/** Why Install skill is off while Claude Code is not set up, when the server gives no sentence of its own. */
const CLAUDE_NOT_READY = "Claude Code is not set up for the organization's sessions yet, so no skill can be read or installed.";

/** What keeps the organization from installing skills now, or null: Claude Code is not set up ([SkillLibrary.claude]). */
export function installBlocker(library: SkillLibrary | undefined): string | null {
  if (!library || library.claude.ready) return null;
  return library.claude.problem ?? CLAUDE_NOT_READY;
}

/**
 * A public GitHub repository's address: https://github.com/{owner}/{repository}, with `.git` or a slash at the end or not.
 * An owner as GitHub makes them, and the server reads them: letters, digits and single hyphens, none first or last.
 */
const GITHUB_REPOSITORY = /^https:\/\/github\.com\/([A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?)\/([A-Za-z0-9._-]{1,100}?)(?:\.git)?\/?$/;

/** What is wrong with an address that names no public GitHub repository. */
export const NOT_A_REPOSITORY = "Not a public GitHub repository's address: https://github.com/{owner}/{repository}.";

/** The owner and name of the repository [url] names, or null when it names none — the server checks it again, strictly. */
export function githubRepository(url: string): { owner: string; name: string } | null {
  const match = GITHUB_REPOSITORY.exec(url.trim());
  if (!match || match[2] === "." || match[2] === ".." || match[2].toLowerCase() === ".git") return null;
  return { owner: match[1], name: match[2] };
}

/** [repository]'s address as the server takes and keeps it: https://github.com/{owner}/{repository}, nothing after. */
export function githubAddress(repository: { owner: string; name: string }): string {
  return `https://github.com/${repository.owner}/${repository.name}`;
}

/** What is wrong with a .zip about to be uploaded, or null. */
export function archiveProblem(file: File): string | null {
  if (!file.name.toLowerCase().endsWith(".zip")) return "Choose a .zip file.";
  if (file.size > MAX_ARCHIVE_MB * 1024 * 1024) return `The archive is larger than ${MAX_ARCHIVE_MB} MB.`;
  return null;
}

/** What is wrong with [name] for a new collection, given the collections installed already ([taken]), or null. */
export function collectionNameProblem(name: string, taken: readonly string[]): string | null {
  const trimmed = name.trim();
  if (!trimmed) return "Name the collection.";
  if (trimmed.length > MAX_COLLECTION_NAME) return `A collection's name is at most ${MAX_COLLECTION_NAME} characters.`;
  // The server holds a name taken whatever its case.
  if (taken.some((other) => other.toLowerCase() === trimmed.toLowerCase())) return `A collection named ${trimmed} is installed already: update it, or name this one differently.`;
  return null;
}

/**
 * A GitHub collection's repository and the commit it was read at, as links — a plugin's marketplace, and no commit link: its
 * commit is of the repository holding the plugin's files, which may be another; null for an archive or an address of
 * anything else.
 */
export function sourceLinks(
  collection: Pick<SkillCollection, "sourceType" | "sourceUrl" | "sourceRef">,
): { repository: string; label: string; commit: string | null } | null {
  if (collection.sourceType === "ARCHIVE" || !collection.sourceUrl) return null;
  const repository = githubRepository(collection.sourceUrl);
  if (!repository) return null;
  const base = githubAddress(repository);
  return {
    repository: base,
    label: `github.com/${repository.owner}/${repository.name}`,
    commit: collection.sourceType === "GITHUB" && collection.sourceRef ? `${base}/commit/${encodeURIComponent(collection.sourceRef)}` : null,
  };
}

/** A collection's kind as its card names it. */
export function sourceKind(collection: Pick<SkillCollection, "sourceType">): string {
  return collection.sourceType === "GITHUB" ? "GitHub" : collection.sourceType === "PLUGIN" ? "Claude Code plugin" : "Archive";
}

/** What a plugin holds besides its skills, in words: "3 commands", "2 agents", "hooks", "1 MCP server", and the rest as named. */
export function leftOutWords(leftOut: LeftOut): string[] {
  const counted = (n: number, one: string, many: string) => (n <= 0 ? [] : [n === 1 ? `1 ${one}` : `${n} ${many}`]);
  return [
    ...counted(leftOut.commands, "command", "commands"),
    ...counted(leftOut.agents, "agent", "agents"),
    ...(leftOut.hooks ? ["hooks"] : []),
    ...counted(leftOut.mcpServers, "MCP server", "MCP servers"),
    ...leftOut.other,
  ];
}

/** [bytes] as the Skills page says them: megabytes, rounded up, or whole gigabytes — as the server words its limits. */
export function sizeText(bytes: number): string {
  const kilobyte = 1024;
  const megabyte = 1024 * kilobyte;
  const gigabyte = 1024 * megabyte;
  if (bytes >= gigabyte && bytes % gigabyte === 0) return `${bytes / gigabyte} GB`;
  // Under a megabyte in kilobytes, so a small collection does not read as a whole megabyte.
  if (bytes < megabyte) return `${Math.max(1, Math.ceil(bytes / kilobyte))} KB`;
  return `${Math.ceil(bytes / megabyte)} MB`;
}

/** The projects a collection is for, as its card says them: "All projects", or the projects' names. */
export function accessLabel(collection: Pick<SkillCollection, "allProjects" | "projects">): string {
  if (collection.allProjects) return "All projects";
  return collection.projects.length === 0 ? "No project" : collection.projects.map((project) => project.name).join(", ");
}

/** A commit as people read it: its first seven characters. */
export function shortCommit(sha: string): string {
  return sha.slice(0, 7);
}

/** "Jun 4, 2026". */
export function formatDay(iso: string | null): string | null {
  if (!iso) return null;
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? null : date.toLocaleDateString(undefined, { month: "short", day: "numeric", year: "numeric" });
}

/** "Jun 4, 2026, 2:05 PM". */
export function formatMoment(iso: string | null): string | null {
  if (!iso) return null;
  const date = new Date(iso);
  return Number.isNaN(date.getTime())
    ? null
    : date.toLocaleString(undefined, { month: "short", day: "numeric", year: "numeric", hour: "numeric", minute: "2-digit" });
}

/** Whether a collection's source is read again to update it — a GitHub repository or a plugin — rather than uploaded. */
export function fromSource(collection: Pick<SkillCollection, "sourceType">): boolean {
  return collection.sourceType !== "ARCHIVE";
}

/** The commit Check for updates found for [collection] when it is not the one installed; null otherwise. */
export function newerCommit(collection: Pick<SkillCollection, "sourceType" | "sourceRef" | "newestCommit">): string | null {
  const newest = collection.newestCommit;
  return fromSource(collection) && newest && newest !== collection.sourceRef ? newest : null;
}

/** When Check for updates last read the library's sources, or null when it never has. */
export function lastChecked(collections: readonly SkillCollection[]): string | null {
  const times = collections.flatMap((collection) => (fromSource(collection) && collection.checkedAt ? [collection.checkedAt] : []));
  return times.length === 0 ? null : times.reduce((latest, time) => (Date.parse(time) > Date.parse(latest) ? time : latest));
}

/** Where a phase stands among the skills' phases. */
function phaseRank(phase: SkillPhase): number {
  return SKILL_PHASES.indexOf(phase);
}

/** One phase's use of a skill: the projects that map it there, each required or offered. */
export interface PhaseUse {
  phase: SkillPhase;
  label: string;
  projects: { name: string; required: boolean }[];
}

/** A skill's uses, a phase at a time in the phases' order. */
export function usesByPhase(uses: readonly SkillUse[]): PhaseUse[] {
  const phases = new Map<SkillPhase, PhaseUse>();
  for (const use of uses) {
    const entry = phases.get(use.phase) ?? { phase: use.phase, label: phaseLabel(use.phase), projects: [] };
    entry.projects.push({ name: use.project, required: use.mode === "REQUIRE" });
    phases.set(use.phase, entry);
  }
  return [...phases.values()].sort((a, b) => phaseRank(a.phase) - phaseRank(b.phase));
}

/**
 * What stops using [collection]'s skills when it is removed — or, given [kept], when it is for those projects only — a
 * project at a time: "Backend: Research, Implement".
 */
export function usesLost(collection: SkillCollection, kept?: readonly string[]): string[] {
  const byProject = new Map<string, Set<SkillPhase>>();
  for (const use of collection.skills.flatMap((skill) => skill.phases)) {
    if (kept?.includes(use.projectId)) continue;
    byProject.set(use.project, (byProject.get(use.project) ?? new Set<SkillPhase>()).add(use.phase));
  }
  const phases = (list: Iterable<SkillPhase>) => [...list].sort((a, b) => phaseRank(a) - phaseRank(b)).map(phaseLabel).join(", ");
  return [...byProject.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([project, list]) => `${project}: ${phases(list)}`);
}
