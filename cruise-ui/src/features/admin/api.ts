import { apiClient } from "@/shared/api/client";
import type { AuditLogEntry } from "@/features/audit/AuditTable";

export type OrganizationStatus = "ACTIVE" | "SUSPENDED" | "PENDING" | "ARCHIVED";

/** A row of `GET /api/admin/organizations` — metadata only: no settings values, no task data. */
export interface AdminOrganization {
  id: string;
  name: string;
  website: string | null;
  status: OrganizationStatus;
  statusReason: string | null;
  statusChangedAt: string | null;
  localSessions: boolean;
  qaEnabled: boolean;
  /** Its work may reach any address, not only public https ones — off unless a platform admin says so. */
  outboundExempt: boolean;
  /** Its projects may run Codex and Gemini by subscription, a login kept on the server — off unless a platform admin says so. */
  engineSubscriptions: boolean;
  /** How many agent sessions it may run at once on this server, of its own; null for the server's limit alone. */
  sessionLimit: number | null;
  projects: { live: number; archived: number };
  firstProject: { name: string; key: string } | null;
  members: number;
  managers: { name: string; email: string }[];
  createdAt: string | null;
  createdBy: string | null;
}

/** Whether a connection is set, never its value: at the organization level, and in how many projects. */
export interface ConnectionPresence {
  organization: boolean;
  projects: number;
}

export interface AdminOrgProject {
  id: string;
  key: string;
  name: string;
  createdAt: string | null;
  createdBy: string | null;
  archivedAt: string | null;
  archivedBy: string | null;
  /** Archived, with a non-empty storage key — the root project can never be deleted. A session still running
   *  in it is only checked by the delete preview, not here. */
  deletable: boolean;
}

/**
 * An integration the platform may restrict, on an organization's page: whether the platform restricts it,
 * whether the organization is allowed it should it be restricted (`enabled` — its switch, which may be set ahead), and so
 * whether it may use it now (`available`: not restricted, or allowed).
 */
export interface AdminOrganizationIntegration {
  /** Its name: `DATA_API`. */
  id: string;
  title: string;
  restricted: boolean;
  enabled: boolean;
  available: boolean;
  /** Who allowed it, by address; null while it is not allowed, for the migration's own, or once their account is gone. */
  enabledBy: string | null;
  enabledAt: string | null;
}

/** An organization with settings of an integration, and whether it is allowed it should the platform restrict it. */
export interface AdminIntegrationOrganization {
  id: string;
  name: string;
  enabled: boolean;
}

/** One integration of `GET /api/admin/integrations`: its card on Organization settings → Connections and its keys. */
export interface AdminIntegration {
  id: string;
  title: string;
  /** Its card's id on Organization settings → Connections. */
  section: string;
  keys: string[];
  connector: string | null;
  /** False for Jira, GitHub, Files and the Claude subscription: the portal cannot work without them. */
  restrictable: boolean;
  restricted: boolean;
  /** The organizations that saved one of its credentials or addresses; those not `enabled` lose it once it is restricted. */
  organizationsWithSettings: AdminIntegrationOrganization[];
}

/** `GET /api/admin/organizations/{id}`: the list row's fields, plus the detail-only ones — its
 *  `projects` replaces the list's `{live, archived}` counts with the organization's projects themselves. */
export type AdminOrganizationDetail = Omit<AdminOrganization, "projects"> & {
  statusChangedBy: string | null;
  /** The server's own limit of concurrent sessions, which holds whatever `sessionLimit` says. */
  platformSessionLimit: number;
  /** The session slots it holds on this server now: its live sessions and the starts being prepared. */
  sessionsInUse: number;
  people: { members: number; disabled: number; managers: { name: string; email: string }[]; invitationsPending: number };
  agents: { active: number; disabled: number };
  connections: { jira: ConnectionPresence; github: ConnectionPresence; slack: ConnectionPresence; claude: ConnectionPresence };
  /** Every integration the platform may restrict, restricted or not, allowed to it or not. */
  integrations: AdminOrganizationIntegration[];
  projects: AdminOrgProject[];
};

/** `GET /api/admin/organizations/{id}/projects/{projectId}/deletion`: what the Delete dialog shows
 *  before asking for the key — counts, the directory that goes, and any reason deletion is refused right now. */
export interface ProjectDeletionPreview {
  projectId: string;
  key: string;
  name: string;
  archived: boolean;
  counts: { tasks: number; bugFixes: number; repositories: number; agents: number; chats: number; snapshots: number };
  directory: string | null;
  blockers: { code: string; message: string }[];
}

/** The 200 answer of `DELETE .../projects/{projectId}` (the r9-contract-fix addendum): the directory is moved aside and
 *  the S3 keys are listed in the request; both are actually removed afterwards, in the background. */
export interface ProjectDeletionResult {
  projectId: string;
  name: string;
  key: string;
  directory: "MOVED_ASIDE" | "MISSING" | "FAILED";
  /** The S3 object count listed for cleanup; null when the org/project has no S3 store. */
  documentsQueued: number | null;
  /** A generic sentence when listing the S3 keys failed; null otherwise. */
  documentsProblem: string | null;
  cleanupInBackground: boolean;
}

/** A page of `GET /api/admin/audit` — as `/api/audit`, its items carry a target when an admin action
 *  named one (an organization, so far). */
export interface AdminAuditPage {
  items: AuditLogEntry[];
  totalElements: number;
  totalPages: number;
  page: number;
}

export interface AdminAuditFilters {
  username?: string;
  module?: string;
  action?: string;
  outcome?: "SUCCESS" | "FAILURE";
  organization?: string;
  page: number;
  size: number;
}

function auditParams(filters: AdminAuditFilters): URLSearchParams {
  const params = new URLSearchParams({ page: String(filters.page), size: String(filters.size) });
  if (filters.username) params.set("username", filters.username);
  if (filters.module) params.set("module", filters.module);
  if (filters.action) params.set("action", filters.action);
  if (filters.outcome) params.set("outcome", filters.outcome);
  if (filters.organization) params.set("organization", filters.organization);
  return params;
}

/** `AdminPerson`: every account on Cruise, across every organization — one row per person. */
export interface AdminPersonOrganization {
  id: string;
  name: string;
  status: OrganizationStatus;
  /** Whether this is their organization's MANAGER. */
  manager: boolean;
}

/** What the row's buttons may do for this person, and why one that can't is hidden or disabled. */
export interface AdminPersonCan {
  disable: boolean;
  enable: boolean;
  makeAdmin: boolean;
  removeAdmin: boolean;
  makeDemo: boolean;
  removeDemo: boolean;
  delete: boolean;
}

export interface AdminPerson {
  id: string;
  email: string;
  name: string | null;
  provider: "LOCAL" | "GOOGLE";
  verified: boolean;
  enabled: boolean;
  platformAdmin: boolean;
  /** A shared demo account: it sees what it reaches and changes no setting and nothing of its own. */
  demo: boolean;
  /** Whether this row is the signed-in ADMIN themselves. */
  self: boolean;
  /** Their oldest organization; [organizations] has every one. */
  organization: AdminPersonOrganization | null;
  /** Every organization they belong to, oldest membership first. */
  organizations: AdminPersonOrganization[];
  invitationPending: boolean;
  /** The organization's name when this person is its only member — deleting the account also closes it and archives its
   *  projects; null otherwise, and for an organization that does not close with its last member. */
  soleMemberOf: string | null;
  /** Every organization the delete would close, [soleMemberOf] among them. */
  soleMemberOfAll: string[];
  createdAt: string;
  lastSeenAt: string | null;
  can: AdminPersonCan;
  blocked: Partial<Record<keyof AdminPersonCan, string>>;
}

/** Every organization [person] belongs to. */
export function organizationsOf(person: AdminPerson): AdminPersonOrganization[] {
  return person.organizations;
}

/** Every organization deleting [person]'s account closes. */
export function closedByDeleteOf(person: AdminPerson): string[] {
  return person.soleMemberOfAll;
}

/** "A", "A and B", "A, B and C". */
export function namesList(names: string[]): string {
  return names.length <= 1 ? (names[0] ?? "") : `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`;
}

export interface AdminPeoplePage {
  items: AdminPerson[];
  total: number;
  page: number;
  size: number;
  /** The Organization filter's choices. */
  organizations: { id: string; name: string }[];
}

export interface AdminPeopleFilters {
  q?: string;
  /** An organization's id, `"none"` for no organization, or left out for every account. */
  org?: string;
  admins?: boolean;
  disabled?: boolean;
  page: number;
  size: number;
}

export interface DeletePersonResult {
  deleted: boolean;
  organizationClosed: boolean;
  consequences: string;
}

function peopleParams(filters: AdminPeopleFilters): URLSearchParams {
  const params = new URLSearchParams({ page: String(filters.page), size: String(filters.size) });
  if (filters.q) params.set("q", filters.q);
  if (filters.org) params.set("org", filters.org);
  if (filters.admins) params.set("admins", "true");
  if (filters.disabled) params.set("disabled", "true");
  return params;
}

export const adminApi = {
  list: () => apiClient.get<AdminOrganization[]>("/api/admin/organizations").then((r) => r.data),
  detail: (id: string) => apiClient.get<AdminOrganizationDetail>(`/api/admin/organizations/${id}`).then((r) => r.data),
  suspend: (id: string, reason: string) =>
    apiClient.post<AdminOrganization>(`/api/admin/organizations/${id}/suspend`, { reason }).then((r) => r.data),
  resume: (id: string) => apiClient.post<AdminOrganization>(`/api/admin/organizations/${id}/resume`).then((r) => r.data),
  setLocalSessions: (id: string, enabled: boolean) =>
    apiClient.put<AdminOrganization>(`/api/admin/organizations/${id}/local-sessions`, { enabled }).then((r) => r.data),
  /** Lets the organization's work reach any address, or holds it to public https addresses again. */
  setOutboundExempt: (id: string, enabled: boolean) =>
    apiClient.put<AdminOrganization>(`/api/admin/organizations/${id}/outbound-exempt`, { enabled }).then((r) => r.data),
  /** Lets the organization's projects run Codex and Gemini by subscription, or holds them to their API keys again. */
  setEngineSubscriptions: (id: string, enabled: boolean) =>
    apiClient.put<AdminOrganization>(`/api/admin/organizations/${id}/engine-subscriptions`, { enabled }).then((r) => r.data),
  /** Gives the organization the QA phases, or takes them away — refused while one of its tasks is in a QA phase. */
  setQa: (id: string, enabled: boolean) =>
    apiClient.put<AdminOrganization>(`/api/admin/organizations/${id}/qa`, { enabled }).then((r) => r.data),
  /** How many sessions the organization may run at once, of its own — 1 or more — or null for the server's limit alone. */
  setSessionLimit: (id: string, limit: number | null) =>
    apiClient.put<AdminOrganization>(`/api/admin/organizations/${id}/session-limit`, { limit }).then((r) => r.data),
  /** Allows the organization an integration the platform restricts, or may restrict, or not — its saved settings stay either way. */
  setIntegration: (id: string, integration: string, enabled: boolean) =>
    apiClient
      .put<AdminOrganizationIntegration>(`/api/admin/organizations/${id}/integrations/${encodeURIComponent(integration)}`, { enabled })
      .then((r) => r.data),
  /** Every integration, whether the platform may restrict it and whether it does now. */
  integrations: () => apiClient.get<AdminIntegration[]>("/api/admin/integrations").then((r) => r.data),
  /** The platform audit (`/admin/audit`): rows with no organization, filtered server-side. */
  audit: (filters: AdminAuditFilters) => apiClient.get<AdminAuditPage>(`/api/admin/audit?${auditParams(filters)}`).then((r) => r.data),
  projectDeletionPreview: (orgId: string, projectId: string) =>
    apiClient.get<ProjectDeletionPreview>(`/api/admin/organizations/${orgId}/projects/${projectId}/deletion`).then((r) => r.data),
  deleteProject: (orgId: string, projectId: string, confirm: string) =>
    apiClient
      .delete<ProjectDeletionResult>(`/api/admin/organizations/${orgId}/projects/${projectId}`, { params: { confirm } })
      .then((r) => r.data),
  /** AdminPeople (`/admin/people`): every account on Cruise, server-paged and filtered. */
  people: (filters: AdminPeopleFilters) => apiClient.get<AdminPeoplePage>(`/api/admin/people?${peopleParams(filters)}`).then((r) => r.data),
  setPersonEnabled: (id: string, enabled: boolean) =>
    apiClient.put<AdminPerson>(`/api/admin/people/${id}/enabled`, { enabled }).then((r) => r.data),
  setPlatformAdmin: (id: string, admin: boolean, confirm?: string) =>
    apiClient.put<AdminPerson>(`/api/admin/people/${id}/platform-admin`, { admin, confirm }).then((r) => r.data),
  /** Makes the account a demo account (the server's `Roles.DEMO`), or takes the role away. */
  setDemo: (id: string, demo: boolean) => apiClient.put<AdminPerson>(`/api/admin/people/${id}/demo`, { demo }).then((r) => r.data),
  deletePerson: (id: string, confirm: string) =>
    apiClient.delete<DeletePersonResult>(`/api/admin/people/${id}`, { params: { confirm } }).then((r) => r.data),
};
