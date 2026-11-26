import { apiClient } from "@/shared/api/client";

/** A project of the person's that holds what an old link names, with the organization it is in. */
export interface ProjectMatch {
  id: string;
  key: string;
  name: string;
  organizationId?: string;
  organizationSlug?: string;
  organizationName?: string;
}

/** Where a project is in its life: in use, made and not used yet (no task), or archived. */
export type ProjectStatus = "ACTIVE" | "NEW" | "ARCHIVED";

/** A project as the Projects page lists it (`GET /api/org/projects`, managers only). */
export interface OrgProjectRow {
  id: string;
  key: string;
  name: string;
  createdAt: string | null;
  /** Who made it — a name, else an email; null for the projects that came with the portal. */
  createdBy: string | null;
  archivedAt: string | null;
  archivedBy: string | null;
  /** The organization's managers, who reach every project, and the people given this one. */
  members: number;
  /** Its tasks not DONE. */
  tasksInProgress: number;
  status: ProjectStatus;
  /** Why its directory on the server is missing; null while it is there. */
  directoryProblem: string | null;
  /** Whether the project follows its organization's QA: false once QA was switched off for it. */
  qaEnabled: boolean;
}

/** The Projects page's API: the organization's projects, for its managers. Nobody deletes a project here. */
export const orgProjectsApi = {
  list: () => apiClient.get<OrgProjectRow[]>("/api/org/projects").then((r) => r.data),

  create: (data: { name: string; key: string }) => apiClient.post<OrgProjectRow>("/api/org/projects", data).then((r) => r.data),

  /** A rename, an archive or restore, or QA switched off for the project or back to its organization's: one at a time. */
  update: (id: string, change: { name: string } | { archived: boolean } | { qa: boolean }) =>
    apiClient.patch<OrgProjectRow>(`/api/org/projects/${id}`, change).then((r) => r.data),
};

export const projectsApi = {
  /**
   * The person's projects that hold a task, by its Jira key, or a chat they may see — oldest first: what a link
   * from before projects had addresses needs.
   */
  locate: (what: { issueKey: string } | { chatId: string }) =>
    apiClient.get<{ matches: ProjectMatch[] }>("/api/projects/locate", { params: what }).then((r) => r.data.matches),

  /** Tells the server [projectId] is the project the person opened last: the one the portal opens after sign-in. */
  rememberLast: (projectId: string) => apiClient.put<void>("/api/users/me/last-project", { projectId }),
};
