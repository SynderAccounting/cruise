import { useMutation, useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { deliveryApi } from "@/features/delivery/api";
import { EMPTY_PIPELINE_FILTERS, toServerQuery } from "@/features/delivery/pipelineFilter";
import { promptProblems, promptsApi, type PromptKey, type PromptLevel, type PromptTemplateView } from "./api";
import { dropPromptDraft } from "./drafts";

/**
 * Every prompt query: a save or a reset on either level reads them all again — a project follows its organization's text.
 * The key names no project, as the settings pages' do: `ProjectScope` drops another project's answers before a page opens.
 */
export const PROMPTS_KEY = ["prompts"];

/**
 * After a save or a reset: the card's draft goes — wherever the person is by then — the card shows the prompt as the
 * server answered at once, not the text before it while the list reads again, and every prompt query reads again.
 */
function changed(qc: QueryClient, level: PromptLevel, view: PromptTemplateView, draftId: string | undefined) {
  dropPromptDraft(draftId);
  qc.setQueryData<PromptTemplateView[]>([...PROMPTS_KEY, level], (list) => list?.map((other) => (other.key === view.key ? view : other)));
  void qc.invalidateQueries({ queryKey: PROMPTS_KEY });
}

/**
 * A save or a reset refused for any other reason than the text itself — somebody saved meanwhile (409), the prompt is gone
 * (404), the right to edit it is (403): what the page shows is out of date, so every prompt query reads again. The draft
 * stays, for the person to copy.
 */
function refused(qc: QueryClient, error: unknown) {
  if (!promptProblems(error)) void qc.invalidateQueries({ queryKey: PROMPTS_KEY });
}

/** The prompts of a level: the tab's project's (PROJECT) or the organization's (ORG). */
export function usePrompts(level: PromptLevel) {
  return useQuery({ queryKey: [...PROMPTS_KEY, level], queryFn: () => promptsApi.list(level) });
}

/** [key]'s versions on [level], read while the card's History is open. */
export function usePromptHistory(level: PromptLevel, key: PromptKey, enabled: boolean) {
  return useQuery({
    queryKey: [...PROMPTS_KEY, level, key, "history"],
    queryFn: () => promptsApi.history(key, level),
    enabled,
  });
}

interface SavePrompt {
  key: PromptKey;
  level: PromptLevel;
  body: string;
  /** The level's own version the text was begun from; null when it had none. */
  baseVersion: number | null;
  /** The card's draft, dropped once the save is through. */
  draftId?: string;
}

interface ResetPrompt {
  key: PromptKey;
  level: PromptLevel;
  /** The level's own version the person saw. */
  baseVersion?: number | null;
  draftId?: string;
}

/** Saves a new version of [key] on [level] — an edit, or a version of the history restored. */
export function useSavePrompt() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ key, level, body, baseVersion }: SavePrompt) => promptsApi.save(key, level, body, baseVersion),
    onSuccess: (view, { level, draftId }) => changed(qc, level, view, draftId),
    onError: (error) => refused(qc, error),
  });
}

/** Reset: [level] follows the level above again. */
export function useResetPrompt() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ key, level, baseVersion }: ResetPrompt) => promptsApi.reset(key, level, baseVersion),
    onSuccess: (view, { level, draftId }) => changed(qc, level, view, draftId),
    onError: (error) => refused(qc, error),
  });
}

/**
 * The full prompt [key] would give task [taskId] if its phase started now, with [body] — the card's unsaved draft — as
 * the template when given. Rendered afresh each time the preview opens: never kept, nor tried again on a failure.
 */
export function usePromptPreview(key: PromptKey, taskId: string | null, body: string | undefined) {
  return useQuery({
    queryKey: [...PROMPTS_KEY, "preview", key, taskId, body ?? null],
    queryFn: () => promptsApi.preview(key, taskId!, body),
    enabled: !!taskId,
    gcTime: 0,
    retry: false,
    refetchOnWindowFocus: false,
  });
}

/** The project's tasks whose key or summary has [search], every one's — a preview's choice. */
export function usePreviewTasks(search: string) {
  const params = toServerQuery({ ...EMPTY_PIPELINE_FILTERS, search }, 1, 8, null);
  return useQuery({
    queryKey: ["delivery", "page", params.toString()],
    queryFn: () => deliveryApi.listPage(params),
    placeholderData: (prev) => prev,
  });
}

/** One run's prompt, whole. It never changes, so it is read once. */
export function useTaskPromptRun(taskId: string, executionId: string | null) {
  return useQuery({
    queryKey: ["delivery", taskId, "prompts", executionId],
    queryFn: () => promptsApi.taskRun(taskId, executionId!),
    enabled: !!executionId,
    staleTime: Infinity,
  });
}
