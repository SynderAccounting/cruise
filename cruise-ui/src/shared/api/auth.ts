import type { InvitationSummary } from "@/features/invitations/api";
import { apiClient } from "./client";

export interface AuthResponse {
  accessToken: string;
  refreshToken: string;
  tokenType: string;
}

/** The organization the server ran the request in: one of [UserResponse.organizations]. */
export interface OrganizationSummary {
  id: string;
  /** Its name in addresses (`/o/{slug}`), which never changes. */
  slug: string;
  name: string;
  status: string;
  /** Whether they run it. */
  manager: boolean;
}

/**
 * One organization the person belongs to, with the projects they reach in it. The pages decide a person's rights from
 * these, never from the request's [UserResponse.roles]: the organization a page names is the one its rights come from.
 */
export interface MembershipSummary {
  id: string;
  /** Its name in addresses (`/o/{slug}`), which never changes. */
  slug: string;
  name: string;
  /** ACTIVE, SUSPENDED, PENDING or ARCHIVED: only an active organization's pages open. */
  status: string;
  /** Whether they run it: a manager reaches every project of it. */
  manager: boolean;
  /** The live projects they reach in it, oldest first, with the roles they hold in each. */
  projects: ProjectSummary[];
  /** The project they opened last in it; null when none, or when it is out of their reach by now. */
  lastProjectId?: string | null;
}

/** A project they can open, with the roles they hold in it. */
export interface ProjectSummary {
  id: string;
  key: string;
  name: string;
  roles: string[];
  /** Whether the project has QA: its organization has it, and it was not switched off for the project. */
  qa: boolean;
}

export interface UserResponse {
  id: string;
  email: string;
  firstName: string | null;
  lastName: string | null;
  /**
   * The roles of the request that asked: platform roles, MANAGER, and the roles held in its project. The pages take only the
   * platform roles from here (`hasRole`): an organization's and a project's come from [organizations].
   */
  roles: string[];
  authProvider: string;
  /** The organization the request ran in; null for a person in none. */
  organization?: OrganizationSummary | null;
  /** The projects of [organization]. */
  projects?: ProjectSummary[];
  /** Every organization the person belongs to, oldest membership first; empty for a person in none. */
  organizations?: MembershipSummary[];
  /**
   * Whether the person may create an organization now: a confirmed address, fewer organizations made than the platform
   * allows, and — for a person in none — sign-up open to everyone.
   */
  canCreateOrganization?: boolean;
  /**
   * The project the server ran the request in: the one it named, else the one a request naming none runs in — the person's
   * last project while they reach it, else the oldest they reach.
   */
  currentProjectId?: string | null;
  /** The project they opened last, as the server remembers it — perhaps out of their reach by now. */
  lastProjectId?: string | null;
  /** Whether the account's address is confirmed — by Google, or by the link the portal mailed. */
  emailVerified?: boolean;
  /** For a person in no organization, what they wait for (`/welcome`); null for every member. */
  onboarding?: Onboarding | null;
  /**
   * Open invitations to the person's confirmed address, members included — except to an organization they already belong
   * to; `[]` for an unconfirmed address.
   */
  invitations?: InvitationSummary[];
}

/** What a signed-in person in no organization sees on `/welcome`. */
export type Onboarding = "VERIFY_EMAIL" | "CREATE_ORGANIZATION" | "WAIT_FOR_INVITATION" | "SIGNUPS_CLOSED" | "INVITED";

/** A way to sign in through another service: Google, GitHub or Atlassian. */
export type SignInProvider = "GOOGLE" | "GITHUB" | "ATLASSIAN";

/** What the portal tells anybody before they sign in. */
export interface AuthOptions {
  /** The email domains this portal lets in, lower case and without "@"; ["*"] when any account may sign in. */
  allowedEmailDomains: string[];
  /** Who may make a new account now. */
  signupMode: "CLOSED" | "INVITE_ONLY" | "OPEN";
  /** Whether the sign-up form makes accounts: the mode is not CLOSED. */
  signUp: boolean;
  /** The Terms page linked under "Create account"; null while none is set. */
  termsUrl: string | null;
  /** The Privacy Policy page linked under "Create account"; null while none is set. */
  privacyUrl: string | null;
  /** Whether the portal sends email now. */
  emailDelivery: boolean;
  /** The services this portal signs in with, in the order their buttons show; only those it is set up for. */
  providers: SignInProvider[];
}

export interface LoginRequest {
  email: string;
  password: string;
}

export const authApi = {
  login: (data: LoginRequest) =>
    apiClient.post<AuthResponse>("/api/auth/login", data).then((r) => r.data),

  me: () =>
    apiClient.get<UserResponse>("/api/auth/me").then((r) => r.data),

  options: () =>
    apiClient.get<AuthOptions>("/api/auth/options").then((r) => r.data),
};

/** Why the portal turned an account away for its email domain, naming the domains it lets in when they are known. */
export function domainRefusal(options: AuthOptions | undefined): string {
  const domains = options?.allowedEmailDomains ?? [];
  if (domains.length === 0 || domains.includes("*")) return "This account's email domain is not allowed on this portal.";
  return `Only ${domains.map((d) => `@${d}`).join(", ")} accounts are allowed.`;
}
