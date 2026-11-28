import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  adminApi,
  type AdminAuditFilters,
  type AdminOrganization,
  type AdminOrganizationDetail,
  type AdminPeopleFilters,
} from "./api";

const ADMIN_PEOPLE_KEY = ["admin", "people"];

export const ADMIN_ORGANIZATIONS_KEY = ["admin", "organizations"];

/** The detail page's own query key — the organization's metadata, its projects and its connections. */
export function adminOrganizationKey(id: string) {
  return ["admin", "organizations", id];
}

/**
 * Every organization on this Cruise (ADMIN only) — one small metadata list; the status tabs' counts are computed on the
 * client rather than a round trip per tab.
 */
export function useAdminOrganizations() {
  return useQuery({ queryKey: ADMIN_ORGANIZATIONS_KEY, queryFn: adminApi.list });
}

/** AdminOrg (`/admin/organizations/{id}`): one organization's metadata, its projects and its admin actions. */
export function useAdminOrganization(id: string) {
  return useQuery({ queryKey: adminOrganizationKey(id), queryFn: () => adminApi.detail(id), enabled: !!id });
}

/** After any of the three organization actions: the row it answers replaces its old one in the cached list, and patches
 *  the detail page's cache too (its extra fields — people, connections, projects — stay as they were). */
function replaceRow(qc: ReturnType<typeof useQueryClient>, row: AdminOrganization) {
  qc.setQueryData<AdminOrganization[]>(ADMIN_ORGANIZATIONS_KEY, (rows) => rows?.map((r) => (r.id === row.id ? row : r)));
  // The list row's own `projects` is `{live, archived}`; the detail's is the array of projects themselves — keep the
  // detail's after the spread, so only the fields the two share are actually patched.
  qc.setQueryData<AdminOrganizationDetail>(adminOrganizationKey(row.id), (detail) =>
    detail ? { ...detail, ...row, projects: detail.projects } : detail,
  );
}

export function useSuspendOrganization() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, reason }: { id: string; reason: string }) => adminApi.suspend(id, reason),
    onSuccess: (row) => replaceRow(qc, row),
  });
}

export function useResumeOrganization() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => adminApi.resume(id),
    onSuccess: (row) => replaceRow(qc, row),
  });
}

/** The platform audit: rows with no organization, one page at a time. */
export function useAdminAudit(filters: AdminAuditFilters) {
  return useQuery({ queryKey: ["admin", "audit", filters], queryFn: () => adminApi.audit(filters) });
}

export function useSetLocalSessions() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => adminApi.setLocalSessions(id, enabled),
    onSuccess: (row) => replaceRow(qc, row),
  });
}

/** An organization's own session limit: its row and its page are patched with the answer, as the switches do. */
export function useSetSessionLimit() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, limit }: { id: string; limit: number | null }) => adminApi.setSessionLimit(id, limit),
    onSuccess: (row) => replaceRow(qc, row),
  });
}

/** The outbound exemption of an organization: its row and its page are patched with the answer, as the other switches do. */
export function useSetOutboundExempt() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => adminApi.setOutboundExempt(id, enabled),
    onSuccess: (row) => replaceRow(qc, row),
  });
}

/**
 * The QA phases of an organization: its row and its page are patched with the answer, as the other switches do. What its
 * own people see follows when they read their organization again ([useOrganization]).
 */
export function useSetQa() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => adminApi.setQa(id, enabled),
    onSuccess: (row) => {
      replaceRow(qc, row);
      qc.invalidateQueries({ queryKey: ["org", "profile"] });
      qc.invalidateQueries({ queryKey: ["delivery", "phase-groups"] });
    },
  });
}

/**
 * Codex and Gemini by subscription for an organization: its row and its page are patched with the answer, as the other
 * switches do, and the engines' list — which says whether the open organization may choose a subscription — is read again.
 */
export function useSetEngineSubscriptions() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => adminApi.setEngineSubscriptions(id, enabled),
    onSuccess: (row) => {
      replaceRow(qc, row);
      void qc.invalidateQueries({ queryKey: ["delivery-engines"] });
    },
  });
}

/**
 * An integration the platform restricts, or may restrict, allowed to organization [orgId] or not: its line on the page is
 * replaced by the answer, and the catalog — who would lose what if restricted — is read again.
 */
export function useSetOrganizationIntegration(orgId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ integration, enabled }: { integration: string; enabled: boolean }) => adminApi.setIntegration(orgId, integration, enabled),
    onSuccess: (changed) => {
      qc.setQueryData<AdminOrganizationDetail>(adminOrganizationKey(orgId), (detail) =>
        detail ? { ...detail, integrations: detail.integrations?.map((i) => (i.id === changed.id ? changed : i)) } : detail,
      );
      void qc.invalidateQueries({ queryKey: ADMIN_INTEGRATIONS_KEY });
    },
  });
}

const ADMIN_INTEGRATIONS_KEY = ["admin", "integrations"];

/** Every integration, whether the platform restricts it, and who has settings of it (Platform settings → Integrations). */
export function useAdminIntegrations() {
  return useQuery({ queryKey: ADMIN_INTEGRATIONS_KEY, queryFn: adminApi.integrations });
}

/** The Delete dialog's preview: counts, the directory that would go, and any reason it can't be
 *  deleted right now. [projectId] null (nothing is being considered for deletion) skips the request. */
export function useProjectDeletionPreview(orgId: string, projectId: string | null) {
  return useQuery({
    queryKey: ["admin", "organizations", orgId, "projects", projectId, "deletion"],
    queryFn: () => adminApi.projectDeletionPreview(orgId, projectId!),
    enabled: !!projectId,
  });
}

/** The hard delete itself: the project leaves the organization's list in the detail cache at once, no refetch needed. */
export function useDeleteProject(orgId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ projectId, confirm }: { projectId: string; confirm: string }) => adminApi.deleteProject(orgId, projectId, confirm),
    onSuccess: (_result, { projectId }) => {
      qc.setQueryData<AdminOrganizationDetail>(adminOrganizationKey(orgId), (detail) =>
        detail ? { ...detail, projects: detail.projects.filter((p) => p.id !== projectId) } : detail,
      );
      void qc.invalidateQueries({ queryKey: ADMIN_ORGANIZATIONS_KEY });
    },
  });
}

/** AdminPeople (`/admin/people`): every account on Cruise, one filtered, server-paged request. The previous
 *  page stays on screen (placeholderData) while a new filter, page or search term is loading — a debounced keystroke
 *  still fires a request, but it no longer flashes the table back to a skeleton. */
export function useAdminPeople(filters: AdminPeopleFilters) {
  return useQuery({ queryKey: [...ADMIN_PEOPLE_KEY, filters], queryFn: () => adminApi.people(filters), placeholderData: (prev) => prev });
}

/** After any people action: simplest and safest is to read the list again — it is paged and filtered every way, so
 *  patching a row into the right cached page for every open filter combination is not worth it. */
function invalidatePeople(qc: ReturnType<typeof useQueryClient>) {
  void qc.invalidateQueries({ queryKey: ADMIN_PEOPLE_KEY });
}

export function useSetPersonEnabled() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => adminApi.setPersonEnabled(id, enabled),
    onSuccess: () => invalidatePeople(qc),
  });
}

/** Grants with `confirm` the typed email; revokes with none. */
export function useSetPlatformAdmin() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, admin, confirm }: { id: string; admin: boolean; confirm?: string }) => adminApi.setPlatformAdmin(id, admin, confirm),
    onSuccess: () => invalidatePeople(qc),
  });
}

/** Makes the account a demo account, or takes the role away. */
export function useSetDemo() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, demo }: { id: string; demo: boolean }) => adminApi.setDemo(id, demo),
    onSuccess: () => invalidatePeople(qc),
  });
}

export function useDeletePerson() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, confirm }: { id: string; confirm: string }) => adminApi.deletePerson(id, confirm),
    onSuccess: () => {
      invalidatePeople(qc);
      void qc.invalidateQueries({ queryKey: ADMIN_ORGANIZATIONS_KEY });
    },
  });
}
