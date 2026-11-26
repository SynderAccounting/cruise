import { apiClient } from "@/shared/api/client";
import type { SettingsApiAdapter } from "@/features/settings/SettingsApiContext";
import type { SettingChange, SettingsEntry, SettingsView, UpdateSettingsRequest } from "@/features/settings/api";

/**
 * Platform settings (`/admin/settings`): the settings workspace over `/api/admin/settings/**` — its own
 * audited writes, module `platform`, with no organization. The view has no `page` query string: it is always the
 * platform's.
 */
export const adminSettingsApi = {
  view: () => apiClient.get<SettingsView>("/api/admin/settings").then((r) => r.data),

  putEntry: (key: string, value: string) =>
    apiClient.put<SettingsEntry>(`/api/admin/settings/entries/${encodeURIComponent(key)}`, { value }).then((r) => r.data),

  /** Save changes: every change a new value — a server setting has nothing above it to reset to. */
  saveEntries: (changes: SettingChange[]) => apiClient.put("/api/admin/settings/entries", { changes }),

  updateRow: (id: string, data: UpdateSettingsRequest) =>
    apiClient.put<SettingsEntry>(`/api/admin/settings/rows/${id}`, data).then((r) => r.data),
};

/** The `SettingsApiContext` adapter platform settings passes: no key is ever overridable here, so `resetEntry` is never
 *  called — it exists to satisfy the shared shape. */
export const ADMIN_SETTINGS_API: SettingsApiAdapter = {
  queryKey: ["admin-settings"],
  view: () => adminSettingsApi.view(),
  putEntry: (key, _level, value) => adminSettingsApi.putEntry(key, value),
  resetEntry: () => Promise.reject(new Error("Platform settings have no organization to reset to.")),
  saveEntries: (_level, changes) => adminSettingsApi.saveEntries(changes),
  updateRow: adminSettingsApi.updateRow,
};
