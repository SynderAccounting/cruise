import { apiClient } from "@/shared/api/client";

/** A member of the organization as one project's People page lists them (`GET /api/project/people`). */
export interface ProjectPerson {
  userId: string;
  /** First and last name; the email when none is set. */
  name: string;
  email: string;
  /** Runs the organization: reaches every project, and is not this page's to change. */
  orgManager: boolean;
  /** Has an access row in this project. */
  access: boolean;
  /** Their roles in this project. */
  roles: string[];
  /** Whether their GitHub token for this project is saved: their work here runs under it (tokens are per project). */
  hasGithubToken: boolean;
}

/** The project the page is about, as the server named it from the request. */
export interface PeopleProject {
  id: string;
  key: string;
  name: string;
  /** Whether the project has QA. */
  qa: boolean;
}

export interface ProjectPeople {
  project: PeopleProject;
  /** Every enabled member of the organization, by name. */
  people: ProjectPerson[];
}

/** One person's access to the project: `access` with exactly `roles`, or none (`roles` ignored). */
export interface ProjectAccessUpdate {
  access: boolean;
  roles: string[];
}

/**
 * The tab's project's people, for its project managers and the organization's managers. The server names the
 * project from the request: nothing here names one.
 */
export const projectPeopleApi = {
  list: () => apiClient.get<ProjectPeople>("/api/project/people").then((r) => r.data),

  update: (userId: string, change: ProjectAccessUpdate) => apiClient.patch(`/api/project/people/${userId}`, change).then(() => undefined),
};
