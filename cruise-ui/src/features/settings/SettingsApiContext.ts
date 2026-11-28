import { createContext, useContext } from "react";
import { settingsApi, type SettingChange, type SettingLevel, type SettingsEntry, type SettingsView, type UpdateSettingsRequest } from "./api";

/**
 * What a settings page talks to: a view to read, and one call per action its rows take. Every page but platform settings
 * (`/admin/settings`) uses [DEFAULT_SETTINGS_API] with no provider of its own — today's project-scoped API at
 * its fixed URLs. [queryKey] prefixes every query and invalidation a page makes, so two pages backed by different
 * endpoints never share a cache.
 */
export interface SettingsApiAdapter {
  queryKey: readonly unknown[];
  view: (page: SettingLevel) => Promise<SettingsView>;
  putEntry: (key: string, level: SettingLevel, value: string) => Promise<SettingsEntry>;
  /** Reset to organization (PROJECT, the default), or the organization's default for its projects removed (ORG). */
  resetEntry: (key: string, level?: SettingLevel) => Promise<unknown>;
  /** Save changes: every change of a page at once. */
  saveEntries: (level: SettingLevel, changes: SettingChange[]) => Promise<unknown>;
  updateRow: (id: string, data: UpdateSettingsRequest) => Promise<SettingsEntry>;
}

export const DEFAULT_SETTINGS_API: SettingsApiAdapter = {
  queryKey: ["settings"],
  view: settingsApi.view,
  putEntry: settingsApi.putEntry,
  resetEntry: settingsApi.resetEntry,
  saveEntries: settingsApi.saveEntries,
  updateRow: (id, data) => settingsApi.update(id, data),
};

const SettingsApiContext = createContext<SettingsApiAdapter>(DEFAULT_SETTINGS_API);

/** Wraps a settings page's tree in its own adapter — platform settings' only, so far. */
export const SettingsApiProvider = SettingsApiContext.Provider;

export function useSettingsApi(): SettingsApiAdapter {
  return useContext(SettingsApiContext);
}
