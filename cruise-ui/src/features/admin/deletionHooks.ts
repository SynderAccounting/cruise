import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type { AdminOrganization, AdminOrganizationDetail } from "./api";
import { deletionApi } from "./deletionApi";
import { ADMIN_ORGANIZATIONS_KEY, adminOrganizationKey } from "./hooks";

/** The Delete dialog's preview: counts, the directory that would go, and any reason it can't be
 *  deleted right now. [projectId] null (nothing is being considered for deletion) skips the request. */
export function useProjectDeletionPreview(orgId: string, projectId: string | null) {
  return useQuery({
    queryKey: ["admin", "organizations", orgId, "projects", projectId, "deletion"],
    queryFn: () => deletionApi.projectPreview(orgId, projectId ?? ""),
    enabled: !!projectId,
  });
}

/** The hard delete itself: the project leaves the organization's list in the detail cache at once, no refetch needed. */
export function useDeleteProject(orgId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ projectId, confirm, deleteDocuments }: { projectId: string; confirm: string; deleteDocuments: boolean }) =>
      deletionApi.deleteProject(orgId, projectId, confirm, deleteDocuments),
    onSuccess: (_result, { projectId }) => {
      qc.setQueryData<AdminOrganizationDetail>(adminOrganizationKey(orgId), (detail) =>
        detail ? { ...detail, projects: detail.projects.filter((p) => p.id !== projectId) } : detail,
      );
      void qc.invalidateQueries({ queryKey: ADMIN_ORGANIZATIONS_KEY });
    },
  });
}

/** The Delete organization dialog's preview: its projects and members, and any reason it can't be deleted right now. */
export function useOrganizationDeletionPreview(orgId: string) {
  return useQuery({
    queryKey: ["admin", "organizations", orgId, "deletion"],
    queryFn: () => deletionApi.organizationPreview(orgId),
  });
}

/** Deletes the organization for good: it leaves the cached list at once and the list is read again. Its own page stays as it
 *  was until the dialog that says what went is closed — the page then leaves for the list. */
export function useDeleteOrganization(orgId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ confirm, deleteDocuments }: { confirm: string; deleteDocuments: boolean }) =>
      deletionApi.deleteOrganization(orgId, confirm, deleteDocuments),
    onSuccess: () => {
      qc.setQueryData<AdminOrganization[]>(ADMIN_ORGANIZATIONS_KEY, (rows) => rows?.filter((row) => row.id !== orgId));
      void qc.invalidateQueries({ queryKey: ADMIN_ORGANIZATIONS_KEY, exact: true });
    },
  });
}
