import axios from "axios";
import { useMutation, useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { MEMBERS_KEY } from "@/features/members/hooks";
import { CHECKLIST_KEY } from "@/features/organization/checklist";
import { readMe } from "@/shared/api/me";
import { orgProjectsApi } from "./api";

/** The Projects page's list: the organization's projects, archived ones included. */
export const ORG_PROJECTS_KEY = ["org", "projects"];

export function useOrgProjects(enabled = true) {
  return useQuery({
    queryKey: ORG_PROJECTS_KEY,
    queryFn: orgProjectsApi.list,
    enabled,
    // A refusal is an answer, not a hiccup: asking again changes nothing.
    retry: (failures, error) => !(axios.isAxiosError(error) && error.response?.status === 403) && failures < 1,
  });
}

/**
 * After a project is made, renamed, archived or restored: the list again, Members' project columns, the person — whose
 * projects the switcher lists — and the checklist's "project" step (its own progress, and the sidebar's d/n). Awaited, so
 * a page opened next already knows the new project.
 */
async function refreshAfterChange(queryClient: QueryClient): Promise<void> {
  void queryClient.invalidateQueries({ queryKey: ORG_PROJECTS_KEY });
  void queryClient.invalidateQueries({ queryKey: MEMBERS_KEY });
  void queryClient.invalidateQueries({ queryKey: CHECKLIST_KEY });
  await readMe();
}

export function useCreateProject() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: orgProjectsApi.create,
    onSuccess: () => refreshAfterChange(queryClient),
  });
}

/** A rename (`name`) or an archive or restore (`archived`) — one at a time, as the server takes them. */
export function useUpdateProject() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ id, change }: { id: string; change: { name: string } | { archived: boolean } | { qa: boolean } }) => orgProjectsApi.update(id, change),
    onSuccess: () => refreshAfterChange(queryClient),
  });
}
