import axios from "axios";
import type { OrgRole } from "@/features/members/api";
import { apiClient } from "@/shared/api/client";

/** Where an invitation stands; `EXPIRED` covers a stored row and a `PENDING` one found past `expiresAt`. */
export type InvitationStatus = "PENDING" | "ACCEPTED" | "DECLINED" | "REVOKED" | "EXPIRED";

/** One project an invitation grants, with the roles it gives there. */
export interface InvitationProjectGrant {
  projectId: string;
  key: string;
  name: string;
  roles: string[];
}

/** A row of the manager's Invitations tab (`GET /api/org/invitations`). */
export interface InvitationListItem {
  id: string;
  email: string;
  orgRole: OrgRole;
  status: InvitationStatus;
  projects: InvitationProjectGrant[];
  invitedBy: { userId: string; name: string } | null;
  createdAt: string | null;
  expiresAt: string;
  sentAt: string | null;
  sendCount: number;
  statusChangedAt: string | null;
  /** On a project's People page: whether the project's manager may act on it (made for this project alone, to a member). */
  editable?: boolean;
}

export interface InvitationsList {
  invitations: InvitationListItem[];
  /** PENDING and not expired — the tab's "Invitations (N)". */
  openCount: number;
}

export interface CreateInvitationRequest {
  email: string;
  orgRole: OrgRole;
  projects: { projectId: string; roles: string[] }[];
}

/** What create, resend and new-link all answer: the row, the link to copy, and whether an email went out. */
export interface InvitationSendResult {
  invitation: InvitationListItem;
  link: string;
  emailSent: boolean;
}

/** `POST /api/invitations/preview`: what the link's own page shows before anyone signs in. */
export interface InvitationPreview {
  status: InvitationStatus;
  /** Null once the invitation is no longer PENDING — the server shows only its status, organization and inviter then. */
  email: string | null;
  organizationName: string;
  orgActive: boolean | null;
  invitedBy: string | null;
  orgRole: OrgRole | null;
  projects: { key: string; name: string; roles: string[] }[];
  expiresAt: string | null;
  /** The address is on a company domain: it signs in with Google alone (stage-2 C.3). Null once not PENDING. */
  googleOnly: boolean | null;
}

/** `GET /api/auth/me`'s `invitations`: an open invitation to the person's address — members included. */
export interface InvitationSummary {
  id: string;
  organizationName: string;
  invitedBy: string | null;
  orgRole: OrgRole;
  projects: { key: string; name: string; roles: string[] }[];
  expiresAt: string;
}

export interface AcceptResponse {
  organization: { id: string; name: string };
  redirectTo: string;
  skippedProjects: string[];
}

/** Exactly one of the two names the invitation: the token from the link's fragment, or its id (`/welcome`). */
export type InvitationRef = { token: string } | { invitationId: string };

export const invitationsApi = {
  list: () => apiClient.get<InvitationsList>("/api/org/invitations").then((r) => r.data),

  create: (data: CreateInvitationRequest) =>
    apiClient.post<InvitationSendResult>("/api/org/invitations", data).then((r) => r.data),

  resend: (id: string) => apiClient.post<InvitationSendResult>(`/api/org/invitations/${id}/resend`).then((r) => r.data),

  newLink: (id: string) => apiClient.post<InvitationSendResult>(`/api/org/invitations/${id}/link`).then((r) => r.data),

  revoke: (id: string) => apiClient.delete(`/api/org/invitations/${id}`),
};

/**
 * Where invitations are listed and made: the organization's, on Members (its managers'), or one project's, on its People
 * page (its project managers' too) — the invited join as members with access to that project alone. Each has its
 * own cached list.
 */
export interface InvitationsScope {
  key: readonly unknown[];
  list: () => Promise<InvitationsList>;
  create: (data: CreateInvitationRequest) => Promise<InvitationSendResult>;
  resend: (id: string) => Promise<InvitationSendResult>;
  newLink: (id: string) => Promise<InvitationSendResult>;
  revoke: (id: string) => Promise<unknown>;
}

export const ORG_INVITATIONS: InvitationsScope = { key: ["org", "invitations"], ...invitationsApi };

/**
 * The tab's project's invitations (`/api/project/invitations`): the server names the project from the request, and makes
 * each a member's with this project's roles — a request names only the address and the roles.
 */
export const PROJECT_INVITATIONS: InvitationsScope = {
  key: ["project", "invitations"],
  list: () => apiClient.get<InvitationsList>("/api/project/invitations").then((r) => r.data),
  create: (data) =>
    apiClient
      .post<InvitationSendResult>("/api/project/invitations", { email: data.email, roles: data.projects[0]?.roles ?? [] })
      .then((r) => r.data),
  resend: (id) => apiClient.post<InvitationSendResult>(`/api/project/invitations/${id}/resend`).then((r) => r.data),
  newLink: (id) => apiClient.post<InvitationSendResult>(`/api/project/invitations/${id}/link`).then((r) => r.data),
  revoke: (id) => apiClient.delete(`/api/project/invitations/${id}`),
};

export const invitationApi = {
  preview: (token: string) => apiClient.post<InvitationPreview>("/api/invitations/preview", { token }).then((r) => r.data),

  accept: (body: InvitationRef) => apiClient.post<AcceptResponse>("/api/invitations/accept", body).then((r) => r.data),

  decline: (body: InvitationRef) => apiClient.post<void>("/api/invitations/decline", body).then((r) => r.data),
};

/** The refusal's code of a failed invitation call ("ALREADY_A_MEMBER", "WRONG_ACCOUNT", …); undefined for anything else. */
export function invitationRefusalCode(error: unknown): string | undefined {
  if (!axios.isAxiosError(error)) return undefined;
  const code = (error.response?.data as { code?: unknown } | undefined)?.code;
  return typeof code === "string" ? code : undefined;
}

/** The `invitationId` a 409 `INVITATION_EXISTS` names, so the form can offer Resend for that invitation. */
export function invitationIdOf(error: unknown): string | undefined {
  if (!axios.isAxiosError(error)) return undefined;
  const id = (error.response?.data as { invitationId?: unknown } | undefined)?.invitationId;
  return typeof id === "string" ? id : undefined;
}

/** Whether a failed accept/decline/preview means the invitation itself is gone — INVITATION_INVALID (404) or a closed one
 *  (ACCEPTED/DECLINED/REVOKED/EXPIRED, 410): the token or id this tab holds no longer answers, unlike a 429 or a 5xx. */
export function invitationClosed(error: unknown): boolean {
  if (!axios.isAxiosError(error)) return false;
  const status = error.response?.status;
  return status === 404 || status === 410;
}

/** "Too many invitations right now — try again in N minutes." for a 429, from its `Retry-After`; undefined otherwise. */
export function tooManyInvitations(error: unknown): string | undefined {
  if (!axios.isAxiosError(error) || error.response?.status !== 429) return undefined;
  const seconds = Number(error.response.headers["retry-after"] ?? 60);
  const minutes = Math.max(1, Math.ceil((Number.isFinite(seconds) ? seconds : 60) / 60));
  return `Too many invitations right now — try again in ${minutes} minute${minutes === 1 ? "" : "s"}.`;
}
