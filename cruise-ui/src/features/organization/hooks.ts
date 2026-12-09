import { useMemo } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type { DeliveryPhase } from "@/features/delivery/api";
import { isQaPhase, PHASES } from "@/features/delivery/task/model";
import { readMe } from "@/shared/api/me";
import { currentProject, useAuth } from "@/shared/hooks/useAuth";
import { claudeSubscriptionApi, organizationApi, type ClaudeMethod, type UpdateOrganization } from "./api";

/**
 * The tab's organization. Its capabilities change rarely — a platform administrator's switch — so it is read once in a
 * while, not per page. The key names no organization: `OrgScope` drops every cached answer when the tab's changes.
 */
export const ORGANIZATION_KEY = ["org", "profile"];

/** The organization's Claude subscription — what AI Engine API, a project's row and the banner read. */
export const CLAUDE_SUBSCRIPTION_KEY = ["org", "claude"];

export function useOrganization() {
  const inOrganization = useAuth((s) => s.currentOrgId !== null);
  return useQuery({ queryKey: ORGANIZATION_KEY, queryFn: organizationApi.get, enabled: inOrganization, staleTime: 5 * 60_000 });
}

/**
 * Whether there is QA where the person is: in the project the tab has open — its organization has QA and it was not
 * switched off for the project — or, on the organization's own pages, in the organization. Yes until the organization is
 * read, and for a person in none: nothing flickers where there is QA — the server refuses QA work elsewhere.
 */
export function useQaAvailable(): boolean {
  const { data } = useOrganization();
  const project = useAuth(currentProject);
  return (data?.capabilities.qa ?? true) && (project?.qa ?? true);
}

/** The phases the person's organization has, in order: every one with QA, and without it those up to Review, then Done. */
export function useOrganizationPhases(): DeliveryPhase[] {
  const qa = useQaAvailable();
  return useMemo(() => (qa ? PHASES : PHASES.filter((phase) => !isQaPhase(phase))), [qa]);
}

/**
 * Whether Members offers the Invitations tab and "Invite people" (true for every organization). Yes
 * until the organization is read, so nothing flickers on first load — the server gates the API itself either way.
 */
export function useInvitationsAvailable(): boolean {
  const { data } = useOrganization();
  return data?.capabilities.invitations ?? true;
}

/**
 * Whether the person's organization may use integration [name] (`DATA_API`, `CONFLUENCE` …): the platform restricts some to
 * the organizations it makes them available to. Yes until the organization is read, and on a server that does not say.
 */
export function useIntegrationAvailable(): (name: string) => boolean {
  const { data } = useOrganization();
  const available = data?.capabilities.integrations;
  return (name) => available?.includes(name) ?? true;
}

/** Why a local-only action is disabled: shown as its tooltip or helper text. */
export const LOCAL_SESSIONS_REASON = "Runs on Cruise's servers — not available for your organization yet.";

/**
 * Whether this organization's sessions may run on this server (`organization.localSessions`) — Chat, Documents →
 * Summary, Initialize repositories, Refresh, Generate AGENTS.md and Merge conflicts all stay behind this gate on the
 * server; the UI disables them with `reason` instead of letting the request fail. Available
 * until the organization is read, so nothing flickers for an organization that has them.
 */
export function useLocalSessions(): { available: boolean; reason: string | null } {
  const { data } = useOrganization();
  const available = data?.localSessions ?? true;
  return { available, reason: available ? null : LOCAL_SESSIONS_REASON };
}

/** Whether the person may use the Projects page: they manage the organization, and this server has the page. */
export function useProjectsPage(): boolean {
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const { data } = useOrganization();
  return manager && data?.capabilities.projects === true;
}

/** Whether this server has the Claude subscription's pages: Claude on Organization settings' AI Engine API, a project's Claude row. */
export function useClaudeSubscriptionPages(): boolean {
  const { data } = useOrganization();
  return data?.capabilities.claudeSubscription === true;
}

/** Leaving one of the person's organizations, from My profile: the caller awaits it, then `readMe()` itself. */
export function useLeaveOrganization() {
  return useMutation({ mutationFn: (organizationId: string) => organizationApi.leave(organizationId) });
}

/** Organization settings → Danger zone → Close organization; what follows a close is the dialog's, as Leave's is. */
export function useCloseOrganization() {
  return useMutation({
    mutationFn: ({ organizationId, confirm }: { organizationId: string; confirm: string }) => organizationApi.close(organizationId, confirm),
  });
}

/** Profile's save. The sidebar names the organization from the person's own record: it is read again after a rename. */
export function useUpdateOrganization() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (patch: UpdateOrganization) => organizationApi.update(patch),
    onSuccess: (organization) => {
      qc.setQueryData(ORGANIZATION_KEY, organization);
      void readMe();
    },
  });
}

/**
 * The organization's QA, by its manager: the organization is replaced with the answer, and the person is read again — which
 * of their projects have QA comes with them.
 */
export function useSetOrganizationQa() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (enabled: boolean) => organizationApi.setQa(enabled),
    onSuccess: (organization) => {
      qc.setQueryData(ORGANIZATION_KEY, organization);
      qc.invalidateQueries({ queryKey: ["delivery", "phase-groups"] });
      void readMe();
    },
  });
}

/** The organization's Claude subscription and its projects' — a manager's. */
export function useClaudeSubscription(enabled = true) {
  return useQuery({ queryKey: CLAUDE_SUBSCRIPTION_KEY, queryFn: claudeSubscriptionApi.get, enabled });
}

/** After a replace or a resume: AI Engine API, every settings page and the banner read again. */
function useClaudeChanged() {
  const qc = useQueryClient();
  return (view: unknown) => {
    qc.setQueryData(CLAUDE_SUBSCRIPTION_KEY, view);
    qc.invalidateQueries({ queryKey: ["settings"] });
    qc.invalidateQueries({ queryKey: ["delivery-config"] });
  };
}

export function useReplaceClaudeToken() {
  const changed = useClaudeChanged();
  return useMutation({
    mutationFn: ({ token, owner }: { token: string; owner: string }) => claudeSubscriptionApi.replace(token, owner),
    onSuccess: changed,
  });
}

/** Sets or replaces the organization's Anthropic API key; a pause of the key it replaces ends with it. */
export function useReplaceClaudeApiKey() {
  const changed = useClaudeChanged();
  return useMutation({
    mutationFn: (key: string) => claudeSubscriptionApi.replaceApiKey(key),
    onSuccess: changed,
  });
}

/** Switches the method the organization's projects run Claude by: AI Engine API's switch, when the one chosen is not set. */
export function useSwitchClaudeMethod() {
  const changed = useClaudeChanged();
  return useMutation({
    mutationFn: (method: ClaudeMethod) => claudeSubscriptionApi.switchMethod(method),
    onSuccess: changed,
  });
}

/** Resumes a paused credential: a project's in use, or the organization's subscription — or its API key, by its method. */
export function useResumeClaude() {
  const changed = useClaudeChanged();
  return useMutation({
    mutationFn: (target?: string | { projectId?: string; method?: ClaudeMethod }) =>
      typeof target === "object" ? claudeSubscriptionApi.resume(target.projectId, target.method) : claudeSubscriptionApi.resume(target),
    onSuccess: changed,
  });
}
