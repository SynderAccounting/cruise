import type { MembershipSummary, ProjectSummary, UserResponse } from "@/shared/api/auth";

/** The person's organizations, oldest membership first. */
export function membershipsOf(user: UserResponse | null): MembershipSummary[] {
  return user?.organizations ?? [];
}

/** The organization [slug] names among the person's, in any case. */
export function membershipBySlug(user: UserResponse | null, slug: string): MembershipSummary | undefined {
  const wanted = slug.toLowerCase();
  return membershipsOf(user).find((membership) => membership.slug.toLowerCase() === wanted);
}

/** The person's organization that holds project [projectId]. */
export function membershipOfProject(user: UserResponse | null, projectId: string | null | undefined): MembershipSummary | undefined {
  return projectId ? membershipsOf(user).find((membership) => membership.projects.some((project) => project.id === projectId)) : undefined;
}

/**
 * The project [key] names among those the person can open in [membership]: by its key in any case, as the server matches
 * it, or by its id.
 */
export function projectByKey(membership: MembershipSummary | undefined, key: string): ProjectSummary | undefined {
  const wanted = key.toLowerCase();
  return membership?.projects.find((project) => project.key.toLowerCase() === wanted || project.id === key);
}

/** Every project of the person's, in any of their organizations, that [key] names: a key is unique in one organization only. */
export function projectsByKey(user: UserResponse | null, key: string): { membership: MembershipSummary; project: ProjectSummary }[] {
  return membershipsOf(user).flatMap((membership) => {
    const project = projectByKey(membership, key);
    return project ? [{ membership, project }] : [];
  });
}

/**
 * The project to open in [membership] where nothing names one: the one the person opened last there while they still reach
 * it, else the one the server ran their request in, else the oldest they reach there; null when they reach none.
 */
export function lastProjectIn(membership: MembershipSummary | undefined, user: UserResponse | null): ProjectSummary | null {
  const projects = membership?.projects ?? [];
  return (
    projects.find((project) => project.id === membership?.lastProjectId) ??
    projects.find((project) => project.id === user?.lastProjectId) ??
    projects.find((project) => project.id === user?.currentProjectId) ??
    projects[0] ??
    null
  );
}

/**
 * The organization to open where nothing names one — after sign-in, at `/`: the one of the project the person opened last,
 * while it is active, else their oldest active one; null when none of theirs is active.
 */
export function homeMembership(user: UserResponse | null): MembershipSummary | null {
  const active = membershipsOf(user).filter((membership) => membership.status === "ACTIVE");
  return active.find((membership) => membership.projects.some((project) => project.id === user?.lastProjectId)) ?? active[0] ?? null;
}

/** A key the server takes (its `ProjectKeys`): 1 to 40 lower-case letters, digits and hyphens, a letter or digit at either end. */
const KEY_FORMAT = /^[a-z0-9](?:[a-z0-9-]{0,38}[a-z0-9])?$/;

/** A key spelled like a project's id: a request would read it as the id. */
const ID_SHAPED = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** The key a project's name suggests: lower case, spaces as hyphens, every other character dropped, 40 at most. */
export function keyFromName(name: string): string {
  return name
    .toLowerCase()
    .trim()
    .replace(/\s+/g, "-")
    .replace(/[^a-z0-9-]/g, "")
    .replace(/-{2,}/g, "-")
    .replace(/^-+/, "")
    .slice(0, 40)
    .replace(/-+$/, "");
}

/** Why [key] cannot be a project's key, as the server would say it; null when it can. */
export function keyProblem(key: string): string | null {
  if (!KEY_FORMAT.test(key)) return "A key is 1 to 40 lower-case letters, digits and hyphens, starting and ending with a letter or a digit";
  if (ID_SHAPED.test(key)) return "A key cannot be spelled like a project's id";
  return null;
}

/** A new project's name and key as the person types them; the key follows the name until they edit it. */
export interface NewProjectDraft {
  name: string;
  key: string;
  keyEdited: boolean;
}

export const EMPTY_PROJECT_DRAFT: NewProjectDraft = { name: "", key: "", keyEdited: false };

/** The key [draft] makes: the one typed, else the one its name suggests. */
export function draftKey(draft: NewProjectDraft): string {
  return draft.keyEdited ? draft.key : keyFromName(draft.name);
}

/** Whether [draft] can be sent: a name, and a key the server's rules take. */
export function draftReady(draft: NewProjectDraft): boolean {
  const key = draftKey(draft);
  return draft.name.trim().length > 0 && key.length > 0 && keyProblem(key) === null;
}

/** The letter a project's avatar shows. */
export function initialOf(name: string): string {
  return name.trim().charAt(0).toUpperCase() || "?";
}
