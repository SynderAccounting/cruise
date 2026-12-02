import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { apiErrorCode } from "@/shared/api/errorMessage";
import { useAuth } from "@/shared/hooks/useAuth";
import { skillsApi, type UpdateSource } from "./api";
import { CLAUDE_NOT_SET_UP, type CollectionAccess, type SkillMapping, type SkillMark, type SkillMarks } from "./types";

/** Everything read about skills: the library, and each project's mapping — all read again after any change of either. */
export const SKILLS_KEY = ["skills"] as const;

/** The organization's library: its key names the organization. */
export function skillLibraryKey(orgId: string | null) {
  return [...SKILLS_KEY, "library", orgId] as const;
}

/** A project's mapping: its key names the project. */
export function projectSkillsKey(projectId: string | null) {
  return [...SKILLS_KEY, "project", projectId] as const;
}

/** The tab's organization's skill collections, each with its skills and the project phases that use them. */
export function useSkillLibrary(enabled = true) {
  const orgId = useAuth((s) => s.currentOrgId);
  return useQuery({ queryKey: skillLibraryKey(orgId), queryFn: skillsApi.library, enabled: enabled && orgId !== null });
}

/** Whether the organization holds a collection of skills; undefined until its library is read. */
export function useSkillsInstalled(): boolean | undefined {
  const { data } = useSkillLibrary();
  return data ? data.collections.length > 0 : undefined;
}

/** The tab's project's skills per phase, and the library's skills it may map — read where the project is open. */
export function useProjectSkills(enabled = true) {
  const projectId = useAuth((s) => s.currentProjectId);
  return useQuery({ queryKey: projectSkillsKey(projectId), queryFn: skillsApi.project, enabled: enabled && projectId !== null });
}

/**
 * After a change of the library or of a mapping, every page reads its skills again — the library counts the phases that
 * use a skill, a project lists the library's skills. Returned, so whoever waits for the change waits for the new answer too.
 */
function useSkillsChanged() {
  const qc = useQueryClient();
  return () => qc.invalidateQueries({ queryKey: SKILLS_KEY });
}

/**
 * Where Install skill reads skills from: a public GitHub repository, by its address as the server takes it, a .zip, or a
 * plugin of the Claude Code marketplace at [url], by its name.
 */
export type SkillSource = { kind: "GITHUB"; url: string } | { kind: "ARCHIVE"; file: File } | { kind: "PLUGIN"; url: string; plugin: string };

/**
 * What Install skill installs: the source, the collection's [name] (empty: the repository's or the plugin's), the projects it
 * is for, its skills' [marks], and for a repository or a plugin [ref], the commit its preview read.
 */
export type InstallSource =
  | { kind: "GITHUB"; url: string; name: string; ref: string | null; access: CollectionAccess; marks: SkillMark[] }
  | { kind: "ARCHIVE"; file: File; name: string; access: CollectionAccess; marks: SkillMark[] }
  | { kind: "PLUGIN"; url: string; plugin: string; name: string; ref: string | null; access: CollectionAccess; marks: SkillMark[] };

/** What [source] holds, read as an install would read it. */
function previewOf(source: SkillSource) {
  if (source.kind === "GITHUB") return skillsApi.previewGitHub(source.url);
  if (source.kind === "PLUGIN") return skillsApi.previewPlugin(source.url, source.plugin);
  return skillsApi.previewArchive(source.file);
}

/** The install [source] asks for. */
function installOf(source: InstallSource) {
  const { name, access, marks } = source;
  if (source.kind === "GITHUB") return skillsApi.installFromGitHub(source.url, name, source.ref, access, marks);
  if (source.kind === "PLUGIN") return skillsApi.installPlugin(source.url, source.plugin, name, source.ref, access, marks);
  return skillsApi.installArchive(name, source.file, access, marks);
}

/**
 * A refusal because Claude Code is not set up ([CLAUDE_NOT_SET_UP]) reads the library again: it says why, and Install
 * waits for it.
 */
function useRefusedForClaude() {
  const changed = useSkillsChanged();
  return (error: unknown) => {
    if (apiErrorCode(error) === CLAUDE_NOT_SET_UP) void changed();
  };
}

/** Reads the plugins of a Claude Code marketplace, by its repository's address; nothing is installed. */
export function useReadMarketplace() {
  const refused = useRefusedForClaude();
  return useMutation({ mutationFn: (url: string) => skillsApi.readMarketplace(url), onError: refused });
}

/** Reads what a source holds, as an install would; nothing is installed, so nothing is read again after it. */
export function usePreviewSkills() {
  const refused = useRefusedForClaude();
  return useMutation({ mutationFn: previewOf, onError: refused });
}

/** Installs a collection; resolves with it, as the server answers, once the library is read again. */
export function useInstallSkills() {
  const changed = useSkillsChanged();
  const refused = useRefusedForClaude();
  return useMutation({ mutationFn: installOf, onSuccess: () => changed(), onError: refused });
}

/**
 * Reads the newest commit of each GitHub and plugin collection, installing nothing; resolves with the collections that could
 * not be read once the library it answers is the page's.
 */
export function useCheckForUpdates() {
  const qc = useQueryClient();
  const orgId = useAuth((s) => s.currentOrgId);
  return useMutation({
    mutationFn: skillsApi.checkForUpdates,
    onSuccess: (checked) => qc.setQueryData(skillLibraryKey(orgId), checked.library),
  });
}

/** A run of Check for updates, as the library's toolbar starts it and its result shows it. */
export type UpdateCheckRun = ReturnType<typeof useCheckForUpdates>;

/** Reads what an update of a collection would change — from [file], for an archive; nothing changes. */
export function usePreviewUpdate() {
  const refused = useRefusedForClaude();
  return useMutation({ mutationFn: ({ id, file }: { id: string; file?: File }) => skillsApi.previewUpdate(id, file), onError: refused });
}

/** Updates a collection with what its preview read: a GitHub or plugin one at the commit read, an archive from its new file. */
export function useUpdateSkillCollection() {
  const changed = useSkillsChanged();
  // A refused update leaves its reason on the collection: the library is read again either way, so the card says it.
  return useMutation({ mutationFn: ({ id, source }: { id: string; source: UpdateSource }) => skillsApi.update(id, source), onSettled: () => changed() });
}

/** Marks a skill of a collection — it runs tests, the phases suggested for it; resolves once the library is read again. */
export function useMarkSkill() {
  const changed = useSkillsChanged();
  return useMutation({
    mutationFn: ({ collectionId, skillId, marks }: { collectionId: string; skillId: string; marks: SkillMarks }) =>
      skillsApi.markSkill(collectionId, skillId, marks),
    onSuccess: () => changed(),
  });
}

/** Makes a collection for the projects chosen; one it is no longer for loses its phases' uses of its skills. */
export function useShareSkillCollection() {
  const changed = useSkillsChanged();
  return useMutation({ mutationFn: ({ id, access }: { id: string; access: CollectionAccess }) => skillsApi.share(id, access), onSuccess: () => changed() });
}

/** Removes a collection, and its skills from every project's phases. */
export function useRemoveSkillCollection() {
  const changed = useSkillsChanged();
  return useMutation({ mutationFn: (id: string) => skillsApi.remove(id), onSuccess: () => changed() });
}

/**
 * Saves the open project's mapping; resolves once the project's skills are read again — after a refusal too, so a library
 * changed meanwhile shows as it is now and the draft keeps only the skills still in it.
 */
export function useSaveProjectSkills() {
  const changed = useSkillsChanged();
  return useMutation({ mutationFn: (phases: SkillMapping) => skillsApi.saveProject(phases), onSettled: () => changed() });
}
