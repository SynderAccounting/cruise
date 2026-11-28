import axios from "axios";
import { apiClient } from "@/shared/api/client";

/**
 * The level a prompt template lives on: the open project's own (PROJECT — the call names the tab's project, as every call
 * does) or its organization's, the default for every project (ORG).
 */
export type PromptLevel = "PROJECT" | "ORG";

/** The prompts a person may edit (v1): the five phases' bodies and the customer-specific part of the code-session rules. */
export type PromptKey = "RESEARCH" | "DESIGN" | "PLAN" | "IMPLEMENT" | "REVIEW" | "PROJECT_RULES";

/** Where the text a run uses comes from: the project's own template, the organization's, or the one built into Cruise. */
export type PromptSource = "BUILTIN" | "ORG" | "PROJECT";

/**
 * A `{{NAME}}` a template may hold. A required one is what the portal must put in itself — document paths, the filing
 * line, the git and pull-request rules, the outcome lines — and appears exactly once; any other one any number of times.
 */
export interface PromptPlaceholder {
  name: string;
  required: boolean;
  description: string;
}

/** The text that applies on the page's level now, and where it comes from. `version` is null for the built-in text. */
export interface PromptEffective {
  source: PromptSource;
  version: number | null;
  body: string;
  updatedBy: string | null;
  updatedAt: string | null;
}

/** The level's own template — its newest version — when it has one. */
export interface PromptOwn {
  version: number;
  body: string;
  updatedBy: string | null;
  updatedAt: string | null;
  /** Why the stored text can't be used now (e.g. a later release added a required placeholder); empty normally. */
  problems?: string[];
}

/** One prompt on a level (`GET /api/prompts?level=`): what applies, the level's own, the built-in text, who may edit. */
export interface PromptTemplateView {
  key: PromptKey;
  title: string;
  description: string;
  placeholders: PromptPlaceholder[];
  effective: PromptEffective;
  own: PromptOwn | null;
  builtin: string;
  differsFromBuiltin: boolean;
  canEdit: boolean;
}

/** A version of a level's template, newest first. A null body is a reset: from then the level followed the one above. */
export interface PromptVersion {
  version: number;
  body: string | null;
  createdBy: string | null;
  createdAt: string;
}

/** What a refused save answers (400): every reason the text cannot be used. */
export interface PromptInvalid {
  code: "PROMPT_INVALID";
  message: string;
  problems: string[];
}

/** The full prompt a task's phase would start with now — with the unsaved draft when one is sent — and what is wrong with it. */
export interface PromptPreview {
  prompt: string;
  problems: string[];
}

/** Which template, of which level and version, a run used. `version` is null for the built-in text. */
export interface PromptTemplateRef {
  source: PromptSource;
  version: number | null;
  /** The first characters of the built-in text's hash, so a change of the built-in text shows; none on older runs. */
  hash?: string | null;
}

/**
 * A session the portal started on a task, whose exact prompt it kept.
 * `phase` is the run's phase key — a phase name, or `BugFix`; `kind` its sort: PHASE, REVIEW_REWORK (a pull-request round,
 * a CI fix, a merge of the base branch), QA_REWORK, QA_HANDOVER or BUGFIX.
 */
export interface TaskPromptRun {
  executionId: string;
  phase: string;
  kind: string;
  repo: string | null;
  startedAt: string | null;
  engine: string | null;
  templates: Partial<Record<PromptKey, PromptTemplateRef>>;
}

/** One run's prompt, whole, as the session was given it. */
export interface TaskPromptRunDetail extends TaskPromptRun {
  prompt: string;
}

/** The problems of a save the server refused as PROMPT_INVALID; null for any other failure. */
export function promptProblems(error: unknown): string[] | null {
  if (!axios.isAxiosError(error) || error.response?.status !== 400) return null;
  const data = error.response.data as Partial<PromptInvalid> | undefined;
  if (data?.code !== "PROMPT_INVALID") return null;
  const problems = Array.isArray(data.problems) ? data.problems.filter((p): p is string => typeof p === "string") : [];
  return problems.length > 0 ? problems : [data.message ?? "The prompt cannot be saved."];
}

const keyPath = (key: PromptKey) => `/api/prompts/${encodeURIComponent(key)}`;

export const promptsApi = {
  /** Every prompt on [level]: the tab's project's (PROJECT) or the organization's (ORG). */
  list: (level: PromptLevel) =>
    apiClient.get<PromptTemplateView[]>("/api/prompts", { params: { level } }).then((r) => r.data),

  /** Saves [body] as [key]'s next version on [level]. */
  /**
   * Saves [body] as [key]'s next version on [level]. [baseVersion] is the level's own version the text was begun from —
   * null when it had none: a version saved since is a 409 PROMPT_CONFLICT, nothing overwritten.
   */
  save: (key: PromptKey, level: PromptLevel, body: string, baseVersion: number | null) =>
    apiClient.put<PromptTemplateView>(keyPath(key), { body, baseVersion }, { params: { level } }).then((r) => r.data),

  /**
   * Reset: [level] follows the level above again; its versions are kept. With [baseVersion] — the own version the person
   * saw — a version saved since is a 409 PROMPT_CONFLICT.
   */
  reset: (key: PromptKey, level: PromptLevel, baseVersion?: number | null) =>
    apiClient
      .delete<PromptTemplateView>(keyPath(key), { params: baseVersion == null ? { level } : { level, baseVersion } })
      .then((r) => r.data),

  /** [key]'s versions on [level], newest first. */
  history: (key: PromptKey, level: PromptLevel) =>
    apiClient.get<PromptVersion[]>(`${keyPath(key)}/history`, { params: { level } }).then((r) => r.data),

  /** The full prompt [key] gives task [taskId] now (the project's level) — with [body] as the template when given. */
  preview: (key: PromptKey, taskId: string, body?: string) =>
    apiClient
      .post<PromptPreview>(`${keyPath(key)}/preview`, body === undefined ? { taskId } : { taskId, body })
      .then((r) => r.data),

  /** One run's prompt, whole. */
  taskRun: (taskId: string, executionId: string) =>
    apiClient.get<TaskPromptRunDetail>(`/api/delivery/${taskId}/prompts/${executionId}`).then((r) => r.data),
};
