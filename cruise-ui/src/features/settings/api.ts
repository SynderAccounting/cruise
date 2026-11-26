import { apiClient } from "@/shared/api/client";

export type SettingsCategory =
  | "INTEGRATION_TOKEN"
  | "SYSTEM_SETTING"
  | "DELIVERY_SETTING";

export interface SettingsEntry {
  id: string;
  key: string;
  value: string;
  hasValue: boolean;
  category: SettingsCategory;
  encrypted: boolean;
  description: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface UpdateSettingsRequest {
  value: string;
  description?: string;
}

/** What the server sends in place of a secret's value (`MASKED_VALUE`): never a value to show again or to send back. */
export const MASKED_VALUE = "••••••••";

/** The level a settings row lives on — and the settings page of that level: project settings, organization settings, the server's. */
export type SettingLevel = "PROJECT" | "ORG" | "PLATFORM";

/** Where the value a page shows comes from: a row on one of the levels, or none — the default in the code applies. */
export type SettingSource = SettingLevel | "DEFAULT";

export interface SettingsViewProject {
  id: string;
  key: string;
  name: string;
}

/** The organization's value of a key the project overrides: no row id and no value when the organization sets none. */
export interface SettingsViewInherited {
  rowId: string | null;
  value: string | null;
  hasValue: boolean;
}

/**
 * A key on a settings page (`GET /api/settings/view`): how the page edits it, the level it lives on, and the row its value
 * comes from now. A secret's value is masked; `hasValue` says whether one is set.
 */
export interface SettingsViewEntry {
  key: string;
  /** The part of the page it belongs to — an id unique on the key's own page. */
  section: string;
  /** TEXT, NUMBER, TOGGLE, JSON, MARKDOWN, MINUTES_FROM_MS, SECRET, MULTISELECT or CUSTOM:<editor>. */
  editor: string;
  homeLevel: SettingLevel;
  /** An organization's key a project may set for itself. */
  overridable: boolean;
  encrypted: boolean;
  /** A part of the product only some organizations have ("QA"); null for everyone's. */
  feature: string | null;
  source: SettingSource;
  rowId: string | null;
  value: string | null;
  hasValue: boolean;
  description: string | null;
  updatedAt: string | null;
  /**
   * Under a project's own value of an organization's key — or of a project's key its organization holds a default of: the
   * organization's.
   */
  inherited: SettingsViewInherited | null;
  /** On the organization's page: the projects that set their own value. */
  overriddenIn: SettingsViewProject[];
}

/** A row the catalog does not place on its level — an unknown key, or a key on another level than its own: edited by id. */
export interface SettingsViewRow {
  rowId: string;
  key: string;
  level: SettingLevel;
  value: string;
  hasValue: boolean;
  encrypted: boolean;
  description: string | null;
  updatedAt: string | null;
}

/**
 * Another live project of the organization whose Jira sync takes this project's issues too: the same Jira host and project,
 * with sync labels that meet.
 */
export interface JiraSyncOverlap {
  projectKey: string;
  projectName: string;
  jiraProjectKey: string;
  /** Its sync label; null when it takes every ready issue of the Jira project. */
  syncLabel: string | null;
}

/** One settings page: its keys in the page's order, and the rows of its level no key of the page explains. */
export interface SettingsView {
  page: SettingLevel;
  project: SettingsViewProject | null;
  organization: { id: string; name: string } | null;
  entries: SettingsViewEntry[];
  unknown: SettingsViewRow[];
  /** On the project page: the projects whose Jira sync would take the same issues. */
  jiraSyncOverlaps: JiraSyncOverlap[];
  /**
   * On the organization's page: every project setting the organization may hold for its projects — its default where it
   * has a row (source ORG), else none (source DEFAULT) — each with the projects that set their own (`overriddenIn`).
   * Empty on the other pages.
   */
  projectDefaults: SettingsViewEntry[];
}

/** One change of a page's Save changes: a new [value] for [key], or [reset] — Reset to organization (PROJECT), the default removed (ORG). */
export interface SettingChange {
  key: string;
  value?: string;
  reset?: boolean;
}

/** What a connection test answers. */
export interface ConnectionCheck {
  status: string;
  reason?: string;
}

/** The session sandbox on this server (`GET /api/admin/sandbox`): the setting, and what the self-check found. */
export interface SessionSandboxStatus {
  /** delivery.session-sandbox is on: every agent run goes into the sandbox, or is refused. */
  enabled: boolean;
  /** The self-check ran a sandbox here. */
  available: boolean;
  /** Why not, in bwrap's own words where it said any. */
  reason: string | null;
  bwrap: string | null;
  version: string | null;
  /** The system's directories every sandbox shows read-only — a link as "/bin -> usr/bin". */
  readOnly: string[];
  /** The tools found outside them, read-only in every sandbox. */
  tools: string[];
  /** Tool paths found and left out of every sandbox, each with why. */
  notMounted: { path: string; reason: string }[];
  checkedAt: string;
  /** The self-check's line, as the server log has it. */
  line: string;
  /** Every sandbox forbids a user namespace inside it; why not, when it does not. */
  noNestedUserns: boolean;
  nestedUsernsNote: string | null;
  /** The repositories' base, as the portal's setting names it: what the server's check script is run with. */
  reposBase: string;
  /** The deep check from the inside — a run as a project and as the root project — once one ran; empty before. */
  checks: { name: string; passed: boolean; detail: string | null }[];
  checksRanAt: string | null;
}

/** What "Send test email" found (`POST /api/admin/email/test`): the server's last reply, or why the message did not go out. */
export interface EmailTestResult {
  ok: boolean;
  response: string | null;
  error: string | null;
  /** What to check when the server refused the credentials. */
  hint: string | null;
}

export const settingsApi = {
  update: (id: string, data: UpdateSettingsRequest) =>
    apiClient.put<SettingsEntry>(`/api/settings/${id}`, data).then((r) => r.data),

  /** Tests a connection as the open project uses it — or, with level ORG, as the organization has it set. */
  testIntegration: (name: string, level?: "ORG") =>
    apiClient
      .get<ConnectionCheck>(`/api/integrations/health/${name}`, { params: level ? { level } : undefined })
      .then((r) => r.data),

  /** A settings page: the open project's, the organization's, or the server's. */
  view: (page: SettingLevel) =>
    apiClient.get<SettingsView>("/api/settings/view", { params: { page } }).then((r) => r.data),

  /**
   * Sets [key] on [level]: its own level, PROJECT for an organization's key — the project's override — or ORG for a
   * project's key: the organization's default for its projects.
   */
  putEntry: (key: string, level: SettingLevel, value: string) =>
    apiClient
      .put<SettingsEntry>(`/api/settings/entries/${encodeURIComponent(key)}`, { value }, { params: { level } })
      .then((r) => r.data),

  /**
   * PROJECT: Reset to organization — deletes the open project's own value of [key], which then follows the organization's.
   * ORG: removes the organization's default of a project's [key].
   */
  resetEntry: (key: string, level: SettingLevel = "PROJECT") =>
    apiClient.delete(`/api/settings/entries/${encodeURIComponent(key)}`, { params: { level } }),

  /** Save changes: every change of a page at once, saved together or none of them. */
  saveEntries: (level: SettingLevel, changes: SettingChange[]) => apiClient.put("/api/settings/entries", { level, changes }),

  /** Sends one test message to the signed-in platform admin, through the email settings as they are now. */
  sendTestEmail: () => apiClient.post<EmailTestResult>("/api/admin/email/test").then((r) => r.data),

  /** The session sandbox's setting and what its self-check found at the portal's start or the last check. */
  sandboxStatus: () => apiClient.get<SessionSandboxStatus>("/api/admin/sandbox").then((r) => r.data),

  /** Runs the session sandbox's self-check again now. */
  checkSandbox: () => apiClient.post<SessionSandboxStatus>("/api/admin/sandbox/check").then((r) => r.data),
};
