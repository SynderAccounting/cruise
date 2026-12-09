import { apiClient } from "@/shared/api/client";

/** What a refused delete is waiting for, by its code (`NOT_ARCHIVED`, `NOT_CLOSED`, `SESSIONS_RUNNING`), in a sentence to show. */
export interface DeletionBlocker {
  code: string;
  message: string;
}

/** `GET /api/admin/organizations/{id}/projects/{projectId}/deletion`: what the Delete dialog shows
 *  before asking for the key — counts, the directory that goes, whether it keeps documents in S3, and any reason deletion
 *  is refused right now. */
export interface ProjectDeletionPreview {
  projectId: string;
  key: string;
  name: string;
  archived: boolean;
  counts: { tasks: number; bugFixes: number; repositories: number; agents: number; chats: number; snapshots: number };
  directory: string;
  blockers: DeletionBlocker[];
  /** Whether it keeps documents in S3: the dialog then asks whether they go too. */
  documentsInS3: boolean;
}

/** What became of a deleted project's or organization's directory in the request: moved aside for removal, missing, not moved. */
export type DirectoryOutcome = "MOVED_ASIDE" | "MISSING" | "FAILED";

/** The 200 answer of `DELETE .../projects/{projectId}`: the directory is moved aside and the S3 keys are listed in the request;
 *  both are actually removed afterwards, in the background. */
export interface ProjectDeletionResult {
  projectId: string;
  name: string;
  key: string;
  directory: DirectoryOutcome;
  /** The S3 object count listed for cleanup; null when the org/project has no S3 store, or its documents were kept. */
  documentsQueued: number | null;
  /** A generic sentence when listing the S3 keys failed; null otherwise. */
  documentsProblem: string | null;
  cleanupInBackground: boolean;
  /** Its documents in S3 were kept, as asked. */
  documentsKept: boolean;
}

/** `GET /api/admin/organizations/{id}/deletion`: its members, each project as its own preview says it, its own directory,
 *  whether any project keeps documents in S3, and any reason the organization can't be deleted right now. */
export interface OrganizationDeletionPreview {
  organizationId: string;
  slug: string;
  name: string;
  status: string;
  members: number;
  projects: ProjectDeletionPreview[];
  directory: string;
  documentsInS3: boolean;
  blockers: DeletionBlocker[];
}

/** The 200 answer of `DELETE /api/admin/organizations/{id}`: each project as its own delete answered, and its own directory. */
export interface OrganizationDeletionResult {
  organizationId: string;
  name: string;
  slug: string;
  projects: ProjectDeletionResult[];
  directory: DirectoryOutcome;
  cleanupInBackground: boolean;
}

/** The platform's deletions for good: an archived project, and a closed or suspended organization with all its projects. */
export const deletionApi = {
  projectPreview: (orgId: string, projectId: string) =>
    apiClient.get<ProjectDeletionPreview>(`/api/admin/organizations/${orgId}/projects/${projectId}/deletion`).then((r) => r.data),
  deleteProject: (orgId: string, projectId: string, confirm: string, deleteDocuments: boolean) =>
    apiClient
      .delete<ProjectDeletionResult>(`/api/admin/organizations/${orgId}/projects/${projectId}`, { params: { confirm, deleteDocuments } })
      .then((r) => r.data),
  organizationPreview: (orgId: string) =>
    apiClient.get<OrganizationDeletionPreview>(`/api/admin/organizations/${orgId}/deletion`).then((r) => r.data),
  deleteOrganization: (orgId: string, confirm: string, deleteDocuments: boolean) =>
    apiClient
      .delete<OrganizationDeletionResult>(`/api/admin/organizations/${orgId}`, { params: { confirm, deleteDocuments } })
      .then((r) => r.data),
};
