import { apiClient } from "@/shared/api/client";

/** What the organization's pages offer in this release: the UI reads these instead of knowing release numbers. */
export interface OrganizationCapabilities {
  /** The Members page's Invitations tab. */
  invitations: boolean;
  /** The Projects page, and the switcher's "All projects" and "New project". */
  projects: boolean;
  /** Organization settings' Profile, Claude and Danger zone tabs, and a project's Claude subscription row. */
  claudeSubscription: boolean;
  /** Everything QA — phases, Start QA, the Bugs tab, the QA role and agents, the QA settings: only where the organization has QA. */
  qa: boolean;
  /**
   * The integrations the organization may use, by name (`JIRA`, `DATA_API` …): every one but those the platform restricts and
   * has not made available to it. Its settings pages already leave the others out.
   */
  integrations: string[];
}

/** The person's organization, as `GET /api/org` describes it to any of its members. */
export interface Organization {
  id: string;
  slug: string;
  name: string;
  website: string | null;
  status: string;
  /** Whether its sessions may run on this server — the platform's switch, read-only here. */
  localSessions: boolean;
  capabilities: OrganizationCapabilities;
}

/** Profile's save: what is sent changes, what is left out stays. An empty website clears it. */
export interface UpdateOrganization {
  name?: string;
  website?: string;
}

/**
 * Why a Claude credential is paused: a subscription's usage limit, or an API key's credit, refusal or rate limit.
 */
export type ClaudePauseKind = "USAGE_LIMIT" | "CREDIT" | "INVALID_KEY" | "RATE_LIMIT" | "INVALID_TOKEN";

/** An open pause of a Claude credential: a subscription whose usage limit was reached, or an API key (its [kind]). */
export interface ClaudePause {
  pausedAt: string;
  /** When it ends by itself; null when only a manager's resume ends it. */
  resumeAt: string | null;
  reason: string | null;
  kind?: ClaudePauseKind;
}

/** Where a Claude subscription's token comes from: the organization's row, a project's own, none. */
export type ClaudeSource = "ORG" | "PROJECT" | "NONE";

/** How a project's Claude runs sign in: its subscription's token, or its Anthropic API key. */
export type ClaudeMethod = "SUBSCRIPTION" | "API_KEY";

/**
 * Organization settings → Connections → AI Engine API (`GET /api/org/claude`): never the token or the key, their last four characters only. The
 * method is the organization's Defaults for projects' — read here, set there.
 */
export interface ClaudeSubscriptionView {
  organization: {
    configured: boolean;
    source: ClaudeSource | null;
    last4: string | null;
    owner: string | null;
    updatedAt: string | null;
    pause: ClaudePause | null;
  };
  /** How the organization's projects run Claude unless one says otherwise. */
  method: ClaudeMethod;
  apiKey: {
    configured: boolean;
    last4: string | null;
    updatedAt: string | null;
    pause: ClaudePause | null;
  } | null;
  projects: {
    id: string;
    key: string;
    name: string;
    /** The subscription's. */
    source: ClaudeSource;
    last4: string | null;
    owner: string | null;
    /** The pause of the credential the project's runs use now. */
    pause: ClaudePause | null;
    method: ClaudeMethod;
    /** The API key's. */
    apiKeySource: ClaudeSource;
    apiKeyLast4: string | null;
  }[];
}

export const organizationApi = {
  get: () => apiClient.get<Organization>("/api/org").then((r) => r.data),
  update: (patch: UpdateOrganization) => apiClient.patch<Organization>("/api/org", patch).then((r) => r.data),
  /** Gives the organization the QA phases, or takes them away — a manager's; refused while one of its tasks is in a QA phase. */
  setQa: (enabled: boolean) => apiClient.put<Organization>("/api/org/qa", { enabled }).then((r) => r.data),
  /**
   * The signed-in person leaves organization [organizationId] — the one the request runs in, so it is named
   * whatever the tab has open. Their account stays, and so do their other organizations.
   */
  leave: (organizationId: string) => apiClient.delete("/api/org/membership", { headers: { "X-Cruise-Org": organizationId } }),
  /**
   * A manager closes organization [organizationId] for good, [confirm] being its name typed exactly: everyone goes from it and
   * its projects are archived. Named like Leave, whatever the tab has open.
   */
  close: (organizationId: string, confirm: string) =>
    apiClient
      .post<ClosedOrganization>("/api/org/close", { confirm }, { headers: { "X-Cruise-Org": organizationId } })
      .then((r) => r.data),
};

/** What closing the organization did: its name, how many members went from it and how many projects were archived. */
export interface ClosedOrganization {
  name: string;
  members: number;
  archived: number;
}

export const claudeSubscriptionApi = {
  get: () => apiClient.get<ClaudeSubscriptionView>("/api/org/claude").then((r) => r.data),
  replace: (token: string, owner: string) =>
    apiClient.put<ClaudeSubscriptionView>("/api/org/claude", { token, owner }).then((r) => r.data),
  /** Sets or replaces the organization's Anthropic API key. */
  replaceApiKey: (key: string) => apiClient.put<ClaudeSubscriptionView>("/api/org/claude/api-key", { key }).then((r) => r.data),
  /** The method the organization's projects run Claude by — its default; a project with a choice of its own keeps it. */
  switchMethod: (method: ClaudeMethod) => apiClient.put<ClaudeSubscriptionView>("/api/org/claude/method", { method }).then((r) => r.data),
  /**
   * Ends the pause of the organization's subscription — or its API key, [method] `API_KEY` — or of the credential the one
   * project [projectId] runs on.
   */
  resume: (projectId?: string, method?: ClaudeMethod) =>
    apiClient
      .post<ClaudeSubscriptionView>("/api/org/claude/resume", { ...(projectId ? { projectId } : {}), ...(method ? { method } : {}) })
      .then((r) => r.data),
};
