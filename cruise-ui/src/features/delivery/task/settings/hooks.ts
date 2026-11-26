import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type { PromptKey } from "@/features/prompts/api";
import { taskSettingsApi, type ApplyScope, type TaskSettings, type TaskSettingsEdit } from "./api";

/**
 * What the task runs on, read again with the task (the key sits under the delivery key, so the task's mutations refresh
 * it) and every minute, as the task's other tabs are.
 */
export function useTaskSettings(taskId: string, enabled = true) {
  return useQuery({
    queryKey: ["delivery", taskId, "settings"],
    queryFn: () => taskSettingsApi.settings(taskId),
    enabled,
    refetchInterval: 60_000,
  });
}

/** Every run of the task, newest first. */
export function useTaskSessions(taskId: string) {
  return useQuery({
    queryKey: ["delivery", taskId, "sessions"],
    queryFn: () => taskSettingsApi.sessions(taskId),
    refetchInterval: 60_000,
  });
}

/**
 * "Use the project's settings": the task takes the project's current engine, models and prompts as a new version. The
 * answer is the settings as they are now, so the tab shows them at once; the rest of the task is read again.
 */
export function useUseProjectSettings(taskId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => taskSettingsApi.useProject(taskId),
    onSuccess: (data) => {
      qc.setQueryData(["delivery", taskId, "settings"], data);
      void qc.invalidateQueries({ queryKey: ["delivery", taskId] });
    },
  });
}

/**
 * Edits what the task keeps (its own engine/model, or one item taken from the project): the answer is the settings as they
 * are now. A refusal because the version moved on (409) reads the settings again, so the page shows what changed.
 */
export function useEditTaskSettings(taskId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: TaskSettingsEdit) => taskSettingsApi.edit(taskId, body),
    onSuccess: (data) => {
      qc.setQueryData(["delivery", taskId, "settings"], data);
      void qc.invalidateQueries({ queryKey: ["delivery", taskId] });
    },
    onError: () => void qc.invalidateQueries({ queryKey: ["delivery", taskId, "settings"] }),
  });
}

/** Applies a saved key to the running tasks that keep another value of it; the tasks' own settings are read again. */
export function useApplyToRunningTasks() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ key, scope }: { key: string; scope: ApplyScope }) => taskSettingsApi.apply(key, scope),
    onSuccess: () => void qc.invalidateQueries({ queryKey: ["delivery"] }),
  });
}

/** The prompt texts the task keeps beside the project's, for the editor block; only for those who may edit them. */
export function useTaskPromptTemplates(taskId: string, enabled: boolean) {
  return useQuery({
    queryKey: ["delivery", taskId, "prompt-templates"],
    queryFn: () => taskSettingsApi.promptTemplates(taskId),
    enabled,
  });
}

/** Saves a prompt text for this task alone, or resets it to the project's: the answer is the settings as they are now. */
export function useEditTaskPromptTemplate(taskId: string) {
  const qc = useQueryClient();
  const refresh = (data: TaskSettings) => {
    qc.setQueryData(["delivery", taskId, "settings"], data);
    void qc.invalidateQueries({ queryKey: ["delivery", taskId] });
  };
  // A refusal because the version moved on (409) reads the settings and the texts again.
  const onError = () => {
    void qc.invalidateQueries({ queryKey: ["delivery", taskId, "settings"] });
    void qc.invalidateQueries({ queryKey: ["delivery", taskId, "prompt-templates"] });
  };
  const save = useMutation({
    mutationFn: ({ key, body, baseVersion }: { key: PromptKey; body: string; baseVersion: number }) => taskSettingsApi.savePromptTemplate(taskId, key, body, baseVersion),
    onSuccess: refresh,
    onError,
  });
  const reset = useMutation({
    mutationFn: ({ key, baseVersion }: { key: PromptKey; baseVersion: number }) => taskSettingsApi.resetPromptTemplate(taskId, key, baseVersion),
    onSuccess: refresh,
    onError,
  });
  return { save, reset };
}
