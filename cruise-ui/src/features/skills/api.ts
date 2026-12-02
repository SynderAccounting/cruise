import { apiClient } from "@/shared/api/client";
import {
  SKILL_PHASES,
  byPhase,
  isSkillPhase,
  type AvailableSkill,
  type CollectionAccess,
  type PhaseSkill,
  type ProjectSkills,
  type SkillCollection,
  type SkillLibrary,
  type SkillMapping,
  type SkillMark,
  type SkillMarks,
  type SkillPhase,
} from "./types";
import type { CheckProblem, Marketplace, SkillPreview, UpdateCheck, UpdatePreview } from "./sourceTypes";

/** The skills endpoints: the organization's library, what a source holds before it is installed, and a project's mapping. */

/** A project's skills as the server sends them: lists it may leave out, and phases or engines of any name. */
interface ProjectSkillsBody {
  phases?: Partial<Record<string, PhaseSkill[] | null>>;
  available?: AvailableSkill[] | null;
  runTests?: boolean | null;
  engines?: Partial<Record<string, string | null>> | null;
  rootProject?: boolean | null;
}

/** The phases suggested for a skill, as the server sends them: the ones a project gives skills to, none when it leaves them out. */
function phasesOf(phases: readonly string[] | null | undefined): SkillPhase[] {
  return (phases ?? []).filter(isSkillPhase);
}

function projectSkillsOf(body: ProjectSkillsBody): ProjectSkills {
  const engines: Partial<Record<SkillPhase, string>> = {};
  for (const phase of SKILL_PHASES) {
    const engine = body.engines?.[phase];
    if (engine) engines[phase] = engine;
  }
  return {
    phases: byPhase((phase) => body.phases?.[phase] ?? []),
    available: (body.available ?? []).map((skill) => ({ ...skill, needsTests: skill.needsTests ?? false, suggestedPhases: phasesOf(skill.suggestedPhases) })),
    runTests: body.runTests ?? true,
    engines,
    rootProject: body.rootProject ?? false,
  };
}

/** The library as the server sends it: one deployed before the page may leave out what it says of Claude and the sandbox. */
type SkillLibraryBody = Omit<SkillLibrary, "claude" | "sandboxOn"> & Partial<Pick<SkillLibrary, "claude" | "sandboxOn">>;

/** What Check for updates answers: the library, and the collections it could not read. */
type UpdateCheckBody = SkillLibraryBody & { checkProblems?: CheckProblem[] | null };

/** What an update applies: an archive's new file, or a GitHub or plugin collection's commit its preview read. */
export type UpdateSource = { file: File } | { ref: string | null };

/** [body] with what it leaves out taken as no obstacle: the server refuses, saying why, what it cannot do. */
function libraryOf(body: SkillLibraryBody): SkillLibrary {
  const collections = body.collections.map((collection) => ({
    ...collection,
    skills: collection.skills.map((skill) => ({ ...skill, suggestedPhases: phasesOf(skill.suggestedPhases) })),
  }));
  return { ...body, collections, claude: body.claude ?? { ready: true, problem: null }, sandboxOn: body.sandboxOn ?? true };
}

/**
 * [file] as the form the server reads an archive from, with the collection's [name], the projects it is for and its skills'
 * [marks] (a part of JSON) when there are.
 */
function archiveForm(file: File, name?: string, access?: CollectionAccess, marks?: SkillMark[]): FormData {
  const form = new FormData();
  if (name !== undefined) form.append("name", name);
  if (access) {
    form.append("allProjects", String(access.allProjects));
    // One part with the ids comma-separated, however many projects: the server takes a form of a bounded number of parts.
    if (access.projectIds.length > 0) form.append("projectIds", access.projectIds.join(","));
  }
  if (marks && marks.length > 0) form.append("marks", JSON.stringify(marks));
  form.append("file", file);
  return form;
}

// A form, not the client's JSON: the browser writes the content type with its boundary.
const MULTIPART = { headers: { "Content-Type": "multipart/form-data" } };

export const skillsApi = {
  /**
   * The organization's collections and their skills, each with the project phases that use it, the room they take, whether
   * Claude Code is set up to read and install skills, and whether sessions run in the sandbox — its managers may read.
   */
  library: () => apiClient.get<SkillLibraryBody>("/api/org/skills").then((r) => libraryOf(r.data)),
  /** What public GitHub repository [url] holds at its newest commit; nothing is installed. */
  previewGitHub: (url: string) => apiClient.post<SkillPreview>("/api/org/skills/collections/preview", { url }).then((r) => r.data),
  /** What [file], a .zip, holds; nothing is installed. */
  previewArchive: (file: File) =>
    apiClient.post<SkillPreview>("/api/org/skills/collections/archive/preview", archiveForm(file), MULTIPART).then((r) => r.data),
  /**
   * Installs every SKILL.md of public GitHub repository [url] as collection [name] (empty: the repository's name), at commit
   * [ref] — the one its preview read: refused (SOURCE_CHANGED) when the repository has moved on since — with its skills'
   * [marks].
   */
  installFromGitHub: (url: string, name: string, ref: string | null, access: CollectionAccess, marks: SkillMark[]) =>
    apiClient
      .post<SkillCollection>("/api/org/skills/collections", { url, name: name || undefined, ref: ref ?? undefined, ...access, marks })
      .then((r) => r.data),
  /** Reads the Claude Code marketplace of public GitHub repository [url]: its plugins, each installable or not; nothing is installed. */
  readMarketplace: (url: string) => apiClient.post<Marketplace>("/api/org/skills/marketplace", { url }).then((r) => r.data),
  /** What plugin [plugin] of the marketplace at [url] holds — its skills, and what is not installed of it; nothing is installed. */
  previewPlugin: (url: string, plugin: string) =>
    apiClient.post<SkillPreview>("/api/org/skills/collections/plugin/preview", { url, plugin }).then((r) => r.data),
  /**
   * Installs the skills of plugin [plugin] of the marketplace at [url] as collection [name] (empty: the plugin's name), at
   * commit [ref] — the one its preview read: refused (SOURCE_CHANGED) when it has moved on since — with their [marks].
   */
  installPlugin: (url: string, plugin: string, name: string, ref: string | null, access: CollectionAccess, marks: SkillMark[]) =>
    apiClient
      .post<SkillCollection>("/api/org/skills/collections/plugin", { url, plugin, name: name || undefined, ref: ref ?? undefined, ...access, marks })
      .then((r) => r.data),
  /** Installs every SKILL.md of [file], a .zip, as collection [name], for the projects [access] names, with its skills' [marks]. */
  installArchive: (name: string, file: File, access: CollectionAccess, marks: SkillMark[]) =>
    apiClient.post<SkillCollection>("/api/org/skills/collections/archive", archiveForm(file, name, access, marks), MULTIPART).then((r) => r.data),
  /** Marks skill [skillId] of collection [id] — it runs tests, the phases suggested for it; answers the collection. */
  markSkill: (id: string, skillId: string, marks: SkillMarks) =>
    apiClient
      .put<SkillCollection>(`/api/org/skills/collections/${encodeURIComponent(id)}/skills/${encodeURIComponent(skillId)}`, marks)
      .then((r) => r.data),
  /** Makes a collection for the projects [access] names: a project it is no longer for loses its phases' uses of its skills. */
  share: (id: string, access: CollectionAccess) =>
    apiClient.put<SkillCollection>(`/api/org/skills/collections/${encodeURIComponent(id)}/projects`, access).then((r) => r.data),
  /**
   * Reads the newest commit each GitHub and plugin collection's source would install now, installing nothing: the library
   * with them, and the collections that could not be read.
   */
  checkForUpdates: () =>
    apiClient.post<UpdateCheckBody>("/api/org/skills/collections/check").then((r): UpdateCheck => {
      const { checkProblems, ...library } = r.data;
      return { library: libraryOf(library), problems: checkProblems ?? [] };
    }),
  /**
   * What an update of collection [id] would change, its source read as the update reads it — a GitHub or plugin one at its
   * newest commit, an archive from [file]; nothing changes.
   */
  previewUpdate: (id: string, file?: File) => {
    const path = `/api/org/skills/collections/${encodeURIComponent(id)}/update/preview`;
    const sent = file ? apiClient.post<UpdatePreview>(path, archiveForm(file), MULTIPART) : apiClient.post<UpdatePreview>(path);
    return sent.then((r) => r.data);
  },
  /**
   * Updates a collection with what its preview read: a GitHub or plugin one at commit `ref` — refused (SOURCE_CHANGED) when
   * its source has moved on since — an archive's files replaced with `file`'s. The skills still there keep their phases and
   * marks.
   */
  update: (id: string, source: UpdateSource) => {
    const path = `/api/org/skills/collections/${encodeURIComponent(id)}/update`;
    const sent = "file" in source ? apiClient.post<SkillCollection>(path, archiveForm(source.file), MULTIPART) : apiClient.post<SkillCollection>(path, { ref: source.ref });
    return sent.then((r) => r.data);
  },
  /** Removes a collection: its skills leave every project's phases. */
  remove: (id: string) => apiClient.delete(`/api/org/skills/collections/${encodeURIComponent(id)}`).then(() => undefined),
  /** The open project's skills per phase, and the library's skills it may map. */
  project: () => apiClient.get<ProjectSkillsBody>("/api/project/skills").then((r) => projectSkillsOf(r.data)),
  /** Replaces the open project's mapping. */
  saveProject: (phases: SkillMapping) => apiClient.put("/api/project/skills", { phases }).then(() => undefined),
};
