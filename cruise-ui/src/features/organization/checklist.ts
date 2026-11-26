import { useQuery } from "@tanstack/react-query";
import { apiClient } from "@/shared/api/client";
import { useAuth } from "@/shared/hooks/useAuth";

/** A checklist step's id — `agents` for an organization without local sessions, `engine` for one with them. */
export type ChecklistStepId = "profile" | "connections" | "agents" | "engine" | "project" | "team";

export interface ChecklistStep {
  id: ChecklistStepId;
  done: boolean;
  /** Whether this step counts toward the progress line (every step does, `team` included). */
  counted: boolean;
  missing: string[];
  /** `profile`: "Acme Ltd · acme.example". */
  summary?: string;
  /** `connections`. */
  jiraConfigured?: boolean;
  githubConfigured?: boolean;
  githubOrg?: string | null;
  /** `project`: null when there is none yet. */
  projectKey?: string | null;
  projectName?: string | null;
  /** `engine`: how the organization's Claude runs sign in — the subscription's token, or the API key. */
  method?: "SUBSCRIPTION" | "API_KEY";
  /** `engine`: whether Claude's credential is set. */
  claude?: boolean;
  /** `engine`: every engine the organization has connected, by name, Claude first. */
  connected?: string[];
  /** `engine`: the engines beside Claude it may connect, by name. */
  others?: string[];
}

export interface Checklist {
  organizationName: string;
  localSessions: boolean;
  /** The effective Jira sync label (`delivery.jira-sync-label`); null while unset. */
  syncLabel: string | null;
  /** The organization's own flag: true unless it was turned off for it (amendment §5). */
  suggested: boolean;
  steps: ChecklistStep[];
}

/** The checklist query key's constant prefix — invalidate with this alone (a fuzzy match) after anything it depends on
 *  changes: a project created or archived, Jira/GitHub/agent settings saved, an agent registered. */
export const CHECKLIST_KEY = ["org", "checklist"] as const;

/**
 * The checklist's full query key, scoped to the organization and the person asking: a sign-out followed by a sign-in as
 * someone else (or a manager of another organization) in the same tab must never show the previous account's cached
 * progress before its own first read comes back.
 */
export function checklistKey(organizationId: string | null | undefined, userId: string | null | undefined) {
  return [...CHECKLIST_KEY, organizationId ?? null, userId ?? null] as const;
}

export const checklistApi = {
  get: () => apiClient.get<Checklist>("/api/org/checklist").then((r) => r.data),
};

/** The checklist, for a manager only — the server answers anyone else 403, so the query stays off for the rest. */
export function useChecklist(enabled: boolean) {
  const organizationId = useAuth((s) => s.currentOrgId);
  const userId = useAuth((s) => s.user?.id ?? null);
  return useQuery({ queryKey: checklistKey(organizationId, userId), queryFn: checklistApi.get, enabled });
}

/** Done among counted steps; undefined while there is nothing to count yet. */
export function checklistProgress(data: Checklist | undefined): { done: number; total: number } | undefined {
  if (!data) return undefined;
  const counted = data.steps.filter((step) => step.counted);
  return { done: counted.filter((step) => step.done).length, total: counted.length };
}

/**
 * The sidebar's "Get started · d/n": a manager's own progress, shared with the checklist page's
 * own read — the same query, not polled again — and null once there is nothing left to do, for anyone but a manager, or
 * for an organization the server does not suggest it to. The page itself stays
 * reachable for any manager regardless — only the sidebar item is gated here.
 */
export function useChecklistProgress(): { done: number; total: number } | null {
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const { data } = useChecklist(manager);
  const progress = checklistProgress(data);
  if (!data?.suggested || !progress || progress.total === 0 || progress.done >= progress.total) return null;
  return progress;
}
