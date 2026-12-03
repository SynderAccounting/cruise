import { useMutation, useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { CHECKLIST_KEY } from "@/features/organization/checklist";
import { SKILLS_KEY } from "@/features/skills/hooks";
import { useAuth } from "@/shared/hooks/useAuth";
import {
  settingsApi,
  type SettingChange,
  type SettingLevel,
  type UpdateSettingsRequest,
} from "./api";
import { NOTIFICATION_CATALOG_KEY } from "./notifications/hooks";
import { useSettingsApi } from "./SettingsApiContext";

const CONNECTION_CHECK_KEY = ["connection-check"];

/** A settings save can finish a checklist step (Jira/GitHub connections, the Claude token, a sync label): its progress
 *  and the sidebar's d/n read again too — and a connection is checked again with the values just saved. */
function invalidateChecklist(qc: QueryClient) {
  void qc.invalidateQueries({ queryKey: CHECKLIST_KEY });
  void qc.invalidateQueries({ queryKey: CONNECTION_CHECK_KEY });
}

/**
 * A project's skills are read with two of its settings — whether its sessions run tests, and the engine of each phase —
 * which decide whether a phase's skills are used: Phases & skills reads them again once a setting changes.
 */
function invalidateSkills(qc: QueryClient) {
  void qc.invalidateQueries({ queryKey: SKILLS_KEY });
}

/**
 * Whether connection [name] works now: the server's own check of it — as the open project uses it or, with [level] ORG,
 * as the organization has it set — asked when its card opens ([enabled]: every value saved, nothing typed and unsaved),
 * again after a save, and by Test connection (`refetch`). A card used to say Connected because its values were saved,
 * whether or not they still worked.
 */
export function useConnectionCheck(name: string, level: "ORG" | undefined, enabled: boolean) {
  // Whose connection it is: the project this tab is in, else — on an organization's pages — the organization's.
  const scope = useAuth((s) => s.currentProjectId ?? s.currentOrgId ?? "-");
  return useQuery({
    queryKey: [...CONNECTION_CHECK_KEY, scope, level ?? "PROJECT", name],
    queryFn: () => settingsApi.testIntegration(name, level),
    enabled,
    retry: false,
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  });
}

export function useUpdateSettings() {
  const api = useSettingsApi();
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, data }: { id: string; data: UpdateSettingsRequest }) => api.updateRow(id, data),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: api.queryKey });
      invalidateChecklist(qc);
    },
  });
}

/**
 * The key of settings page [page]'s view behind the adapter key [prefix]: it names the tab's organization and project, as
 * the request does, so one project's settings never show as another's.
 */
export function useSettingsViewKey(prefix: readonly unknown[], page: SettingLevel): readonly unknown[] {
  const orgId = useAuth((s) => s.currentOrgId);
  const projectId = useAuth((s) => s.currentProjectId);
  return [...prefix, "view", page, orgId, projectId];
}

/**
 * A settings page, read through the page's `SettingsApiContext` adapter — every page but platform settings keeps today's
 * fixed URLs. [subscribed] false leaves the query alone, neither read nor kept, until it is true again: the search's copy,
 * while the search is closed.
 */
export function useSettingsView(page: SettingLevel, enabled = true, subscribed = true) {
  const api = useSettingsApi();
  return useQuery({
    queryKey: useSettingsViewKey(api.queryKey, page),
    queryFn: () => api.view(page),
    enabled,
    subscribed,
  });
}

/** Saves one key on one level; every settings page and list reads again. */
export function usePutSettingEntry() {
  const api = useSettingsApi();
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ key, level, value }: { key: string; level: SettingLevel; value: string }) => api.putEntry(key, level, value),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: api.queryKey });
      // What the task card reads off the settings — the executors' defaults among them — reads again too.
      void qc.invalidateQueries({ queryKey: ["delivery-config"] });
      invalidateChecklist(qc);
    },
  });
}

/** Save changes: every change of a page in one request; every settings page and list reads again. */
export function useSaveSettings() {
  const api = useSettingsApi();
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ level, changes }: { level: SettingLevel; changes: SettingChange[] }) => api.saveEntries(level, changes),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["delivery-config"] });
      // A connection saved may connect a channel of the Notifications section, or take one away.
      void qc.invalidateQueries({ queryKey: NOTIFICATION_CATALOG_KEY });
      invalidateChecklist(qc);
      invalidateSkills(qc);
      // The page drops its draft once the save resolves, so the view it shows then must already hold the saved values.
      return qc.invalidateQueries({ queryKey: api.queryKey });
    },
  });
}

/**
 * Deletes one key's row on a level: the project's own (PROJECT, Reset to organization), or the organization's default for
 * its projects (ORG); every settings page and list reads again.
 */
export function useResetSettingEntry() {
  const api = useSettingsApi();
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ key, level = "PROJECT" }: { key: string; level?: SettingLevel }) => api.resetEntry(key, level),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: api.queryKey });
      void qc.invalidateQueries({ queryKey: ["delivery-config"] });
      invalidateChecklist(qc);
      invalidateSkills(qc);
    },
  });
}
