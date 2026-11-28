import type { OrganizationSummary, ProjectSummary, UserResponse } from "./types.js";

/** Every project [user] can open: the flat list, else (a portal that sends only organizations) the organizations' own. */
function allProjects(user: UserResponse): ProjectSummary[] | undefined {
  return user.projects ?? user.organizations?.flatMap((organization) => organization.projects);
}

/** The project the portal ran [user]'s request in, among those they can open; undefined when it ran in none. */
export function currentProject(user: UserResponse): ProjectSummary | undefined {
  return allProjects(user)?.find((project) => project.id === user.currentProjectId);
}

/** The organization of [user]'s that [named] names — by its id or its slug, in any case. */
export function organizationNamed(user: UserResponse, named: string): OrganizationSummary | undefined {
  const wanted = named.toLowerCase();
  return user.organizations?.find((organization) => organization.id.toLowerCase() === wanted || organization.slug.toLowerCase() === wanted);
}

/** The organization the portal ran [user]'s request in; undefined when it ran in none or the portal sends no organizations. */
export function currentOrganization(user: UserResponse): OrganizationSummary | undefined {
  const organizations = user.organizations;
  if (!organizations) return undefined;
  const asked = user.organization;
  const byAddress = organizations.find(
    (organization) => (asked?.id && organization.id === asked.id) || (asked?.slug && organization.slug.toLowerCase() === asked.slug.toLowerCase()),
  );
  return byAddress ?? organizations.find((organization) => organization.projects.some((project) => project.id === user.currentProjectId));
}

/** The organizations of [user] that hold a project [named] — by its id or its key, in any case. */
export function organizationsHolding(user: UserResponse, named: string): OrganizationSummary[] {
  const wanted = named.toLowerCase();
  return (user.organizations ?? []).filter((organization) =>
    organization.projects.some((project) => project.id.toLowerCase() === wanted || project.key.toLowerCase() === wanted),
  );
}

/**
 * The project of [user]'s that [named] names — by its id or its key, in any case, as the portal matches them. Among the
 * organizations' projects when the portal sends them (only [org]'s when given — by its id or slug), else among the flat list.
 */
export function projectNamed(user: UserResponse, named: string, org?: string): ProjectSummary | undefined {
  const wanted = named.toLowerCase();
  const matches = (project: ProjectSummary) => project.id.toLowerCase() === wanted || project.key.toLowerCase() === wanted;
  if (user.organizations) {
    const scope = org === undefined ? user.organizations : [organizationNamed(user, org)].filter((organization) => organization !== undefined);
    return scope.flatMap((organization) => organization.projects).find(matches);
  }
  return user.projects?.find(matches);
}
