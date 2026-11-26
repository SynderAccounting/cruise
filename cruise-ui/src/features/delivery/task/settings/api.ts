import { apiClient } from "@/shared/api/client";
import type { PromptKey, PromptTemplateRef } from "@/features/prompts/api";

/** One setting's value as the task sees it, and the level it comes from; a null value with DEFAULT is "no row stored". */
export interface TaskSettingValue {
  value: string | null;
  /** TASK: set for this task only (the Edit dialog). */
  from: "PROJECT" | "ORG" | "PLATFORM" | "DEFAULT" | "TASK";
  fallback?: string;
}

/** One task-scoped setting: what the next session uses, what v1 recorded, and what the project holds now. */
export interface TaskSettingEntry {
  key: string;
  /** ENGINE, PROMPTS, AGENT, CI, REVIEWERS or REPOSITORIES. */
  group: string;
  next: TaskSettingValue;
  snapshot: TaskSettingValue | null;
  backend: TaskSettingValue;
  /** True when the task keeps this setting at its version: `next` is then the kept value, `backend` the project's now. */
  kept: boolean;
  /** The kept value was set for this task: "changed for this task", not a difference from the project. */
  setForTask: boolean;
}

/** A prompt template as recorded: its level and version, or the hash of the built-in text; TASK is the task's own text. */
export type TaskPromptUse = Omit<PromptTemplateRef, "source"> & { source: PromptTemplateRef["source"] | "TASK" };

export interface TaskPromptEntry {
  key: string;
  next: TaskPromptUse;
  snapshot: TaskPromptUse | null;
  /** The template a task starting now would get. */
  backend: TaskPromptUse;
  kept: boolean;
  /** The kept template is the task's own text. */
  setForTask: boolean;
}

export interface TaskPhaseEngine {
  phase: string;
  /** RAN: the latest run of the phase; NEXT: what the next session would use. */
  state: "RAN" | "NEXT";
  engine?: string | null;
  model?: string | null;
  reportedModel?: string | null;
  runner?: "LOCAL" | "EXTERNAL" | null;
  agent?: string | null;
}

export interface TaskSnapshotVersion {
  version: number;
  reason: "START" | "MID_TASK" | "USE_PROJECT" | "EDIT" | "PROJECT_APPLIED";
  createdAt: string;
  createdBy: string | null;
  /** The keys whose value or template differs from the version before (a setting key, or a prompt key). */
  changedKeys: string[];
  /** Runs of the task started on this version. */
  sessions: number;
}

/** `GET /api/delivery/{taskId}/settings`. */
export interface TaskSettings {
  snapshot: TaskSnapshotVersion | null;
  entries: TaskSettingEntry[];
  prompts: TaskPromptEntry[];
  phases: TaskPhaseEngine[];
  versions: TaskSnapshotVersion[];
  /** The caller may press "Use the project's settings" (the task's owner or an admin, with a snapshot). */
  canUseProject: boolean;
  /** The caller may edit what the task keeps (same rule as `canUseProject`). */
  canEdit: boolean;
  /** Any kept entry or prompt has `backend` other than `next`. */
  projectDiffers: boolean;
  /** The caller may read and write the task's own prompt texts (a manager, a project manager or a lead). */
  canEditPrompts: boolean;
  /** The caller may read them: a prompt editor, or the task's owner — whose GitHub token the session runs them under. */
  canReadPrompts?: boolean;
}

/** One prompt as the editor sees it: the text the task keeps and the project's now (`GET /api/delivery/{taskId}/prompt-templates`). */
export interface TaskPromptTemplate {
  key: PromptKey;
  next: TaskPromptUse;
  body: string;
  backend: TaskPromptUse;
  backendBody: string;
  setForTask: boolean;
}

/** One run of the task, of any kind (`GET /api/delivery/{taskId}/sessions`, newest first). */
export interface TaskSession {
  executionId: string;
  phase: string;
  kind: string;
  repo: string | null;
  state: string;
  startedAt: string | null;
  finishedAt: string | null;
  runner: "LOCAL" | "EXTERNAL" | null;
  agent: string | null;
  engine: string | null;
  model: string | null;
  reportedModel: string | null;
  authMethod: string | null;
  settingsVersion: number | null;
  /** Keys of the task-scoped settings whose live value differed from the version at launch. */
  drift: string[];
  promptKept: boolean;
  templates: Partial<Record<PromptKey, TaskPromptUse>>;
}

/** `PUT /api/delivery/{taskId}/settings`: the version the caller saw, then what to change (at least one of the two). */
export interface TaskSettingsEdit {
  baseVersion: number;
  /** The task's new raw `delivery.models-by-phase` value. */
  modelsByPhase?: string;
  /** Keys to take from the project as it is now, one by one: `delivery.models-by-phase` and/or prompt keys. */
  useProject?: string[];
}

/** Where a project's or organization's save may reach running tasks. */
export type ApplyScope = "PROJECT" | "ORG";

/** `GET /api/delivery/running-tasks/reach`: running tasks whose kept value of the key is not the project's now. */
export interface RunningTasksReach {
  differ: number;
  /** Of those, the ones that have it set for the task: never touched. */
  setForTask: number;
}

export interface RunningTasksApplied {
  applied: number;
  skipped: number;
}

export const taskSettingsApi = {
  settings: (taskId: string) => apiClient.get<TaskSettings>(`/api/delivery/${taskId}/settings`).then((r) => r.data),
  useProject: (taskId: string) => apiClient.post<TaskSettings>(`/api/delivery/${taskId}/settings/use-project`).then((r) => r.data),
  edit: (taskId: string, body: TaskSettingsEdit) => apiClient.put<TaskSettings>(`/api/delivery/${taskId}/settings`, body).then((r) => r.data),
  reach: (key: string, scope: ApplyScope) =>
    apiClient.get<RunningTasksReach>("/api/delivery/running-tasks/reach", { params: { key, scope } }).then((r) => r.data),
  apply: (key: string, scope: ApplyScope) => apiClient.post<RunningTasksApplied>("/api/delivery/running-tasks/apply", { key, scope }).then((r) => r.data),
  promptTemplates: (taskId: string) => apiClient.get<TaskPromptTemplate[]>(`/api/delivery/${taskId}/prompt-templates`).then((r) => r.data),
  savePromptTemplate: (taskId: string, key: PromptKey, body: string, baseVersion: number) =>
    apiClient.put<TaskSettings>(`/api/delivery/${taskId}/prompt-templates/${encodeURIComponent(key)}`, { body, baseVersion }).then((r) => r.data),
  resetPromptTemplate: (taskId: string, key: PromptKey, baseVersion: number) =>
    apiClient.delete<TaskSettings>(`/api/delivery/${taskId}/prompt-templates/${encodeURIComponent(key)}`, { params: { baseVersion } }).then((r) => r.data),
  sessions: (taskId: string) => apiClient.get<TaskSession[]>(`/api/delivery/${taskId}/sessions`).then((r) => r.data),
};
