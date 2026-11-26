import { apiClient } from "@/shared/api/client";
import type { SignInProvider } from "@/shared/api/auth";

// ── The signed-in person's own account ────────────────────────────────────────
// My profile (`/profile`) uses these; managers change other people on the Members page (/api/org/members).

/**
 * The project whose roles My profile shows: the one the server runs the person's request in — the project they opened last
 * while they reach it, else the oldest they reach — with whether their GitHub token for it is saved.
 */
export interface RoleProject {
  id: string;
  key: string;
  name: string;
  organizationId: string;
  organizationName: string;
  hasGithubToken: boolean;
}

export interface MyProfile {
  email: string;
  firstName: string | null;
  lastName: string | null;
  /** The roles held in [roleProject], with the platform's and MANAGER. */
  roles: string[];
  authProvider: string;
  /** Null for a person who reaches no project: in no organization, or in one with no project of theirs yet. */
  roleProject: RoleProject | null;
}

/** The person's name; nobody picks a role for themselves — a project's roles are given on its People page. */
export interface UpdateProfileRequest {
  firstName?: string;
  lastName?: string;
}

/** One project the person reaches, and whether their GitHub token for it is saved. Tokens are per project: none is the account's. */
export interface ProjectGithubToken {
  projectId: string;
  projectKey: string;
  projectName: string;
  organizationId: string;
  organizationSlug: string;
  organizationName: string;
  hasGithubToken: boolean;
}

/** The person's GitHub tokens: whether each project's is saved — never a value. */
export interface UserTokens {
  /** Every project the person reaches, active organizations first. */
  projects: ProjectGithubToken[];
}

export type TokenTestStatus = "OK" | "FAILED" | "NOT_CONFIGURED";

export interface SingleTestResult {
  status: TokenTestStatus;
  reason?: string;
}

export const profileApi = {
  get: () => apiClient.get<MyProfile>("/api/users/me/profile").then((r) => r.data),

  update: (data: UpdateProfileRequest) => apiClient.put<MyProfile>("/api/users/me/profile", data).then((r) => r.data),
};

export const tokensApi = {
  get: () => apiClient.get<UserTokens>("/api/users/me/tokens").then((r) => r.data),

  /** Saves project [projectId]'s GitHub token; a blank one clears it. */
  setProject: (projectId: string, githubToken: string) =>
    apiClient.put<UserTokens>(`/api/users/me/tokens/projects/${projectId}`, { githubToken }).then((r) => r.data),

  /** Saves the same token for each of [projectIds]: all of them, or — refused — none. */
  setProjects: (projectIds: string[], githubToken: string) =>
    apiClient.put<UserTokens>("/api/users/me/tokens/projects", { projectIds, githubToken }).then((r) => r.data),

  /** Tests [token] as typed, else project [projectId]'s saved one, against the repositories of the project. */
  testGithub: (body: { token?: string; projectId: string }) =>
    apiClient.post<SingleTestResult>("/api/users/me/tokens/test/github", body).then((r) => r.data),
};

// ── How the person signs in ────────────────────────────────────────────────────

/** One service the person can sign in with, linked or not. */
export interface SignInMethod {
  provider: SignInProvider;
  /** Whether the account is linked to an account of the service. */
  linked: boolean;
  /** What the service calls them: the GitHub login, the Atlassian or Google address; null while not linked. */
  name: string | null;
  linkedAt: string | null;
  lastUsedAt: string | null;
  /** Whether Unlink is offered: never for Google, which signs in by the address itself, nor for the last way in. */
  canUnlink: boolean;
}

/** The ways into the account: a password, and each service this portal signs in with. */
export interface SignInMethods {
  hasPassword: boolean;
  methods: SignInMethod[];
}

export const signInMethodsApi = {
  get: () => apiClient.get<SignInMethods>("/api/auth/sign-in-methods").then((r) => r.data),

  /** Where the browser goes to link [provider]: the service's sign-in, carrying a one-time link code. */
  link: (provider: SignInProvider) =>
    apiClient
      // withCredentials: the response sets the cookie the trip to the service is checked against — the API may be on another host.
      .post<{ url: string }>(`/api/auth/sign-in-methods/${provider.toLowerCase()}/link`, null, { withCredentials: true })
      .then((r) => r.data.url),

  unlink: (provider: SignInProvider) => apiClient.delete(`/api/auth/sign-in-methods/${provider.toLowerCase()}`).then(() => undefined),
};
