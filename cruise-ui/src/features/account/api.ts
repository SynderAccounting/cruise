import axios from "axios";
import { apiClient } from "@/shared/api/client";
import type { AuthResponse, SignInProvider } from "@/shared/api/auth";

/** The address an account form was about, as the server answers it — the same whether or not it has an account. */
export interface AddressResponse {
  email: string;
}

/** What a confirmation link's page did: confirmed the address and set the password chosen, or found it confirmed before. */
export interface VerifyEmailResponse {
  status: "VERIFIED" | "ALREADY_VERIFIED";
  email: string;
}

/**
 * The codes of the account endpoints' refusals (`{message, code}`). `USE_GOOGLE`: a mailed link of an address whose
 * organization's Google Workspace alone signs it in.
 */
export type AccountRefusalCode =
  | "SIGNUP_CLOSED"
  | "DOMAIN_NOT_ALLOWED"
  | "TOKEN_EXPIRED"
  | "TOKEN_INVALID"
  | "USE_GOOGLE"
  | "SETUP_DONE"
  | "SETUP_CODE_WRONG"
  | "PASSWORD_REFUSED";

/** The setup page of a new installation: the code from the portal's log, and the first administrator's address and password. */
export interface FirstAdminRequest {
  code: string;
  email: string;
  password: string;
}

/** The sign-up form: a name and an address — no password, which the mailed link's page sets. */
export interface SignUpRequest {
  name: string;
  email: string;
  /** An open invitation's token: lets the form make an account for its address even while sign-up is CLOSED. */
  invitationToken?: string;
}

const API_URL = import.meta.env.VITE_API_URL || "";

/**
 * Making an account and the links the portal mails (`/api/auth/signup`, `/email/*`, `/password/*`): public, so the API
 * client sends no token with them and never answers their refusals by signing the person out. The CLI page's code needs the
 * token just made by its own sign-in, and nothing else: it is sent without the client, whatever this browser stores.
 */
export const accountApi = {
  /** Whether the setup page may make the first administrator now: the portal holds no account yet. */
  firstAdminNeeded: () =>
    apiClient.get<{ needed: boolean }>("/api/auth/first-admin").then((r) => r.data.needed),

  /** Makes the first platform administrator and signs them in: the tokens of a password sign-in. */
  createFirstAdmin: (data: FirstAdminRequest) =>
    apiClient.post<AuthResponse>("/api/auth/first-admin", data).then((r) => r.data),

  signUp: (data: SignUpRequest) => apiClient.post<AddressResponse>("/api/auth/signup", data).then((r) => r.data),

  resendConfirmation: (email: string) =>
    apiClient.post<AddressResponse>("/api/auth/email/resend", { email }).then((r) => r.data),

  /** Confirms the address of the link's [token] and sets [password] — chosen on the link's page — on its account. */
  verifyEmail: (token: string, password: string) =>
    apiClient.post<VerifyEmailResponse>("/api/auth/email/verify", { token, password }).then((r) => r.data),

  forgotPassword: (email: string) =>
    apiClient.post<AddressResponse>("/api/auth/password/forgot", { email }).then((r) => r.data),

  resetPassword: (token: string, password: string) =>
    apiClient.post<AddressResponse>("/api/auth/password/reset", { token, password }).then((r) => r.data),

  /**
   * Finishes a sign-in that waited for its address to be confirmed: the [token] of the mailed link, in the browser that
   * started it. Answers the one-time code `/oauth2/callback` exchanges.
   */
  confirmSignIn: (token: string) =>
    // withCredentials: the browser's cookie of the sign-in is half of the proof — on a portal whose API is on another host too.
    apiClient.post<{ code: string }>("/api/auth/sign-in/confirm", { token }, { withCredentials: true }).then((r) => r.data.code),

  /** A one-time code for the Cruise CLI, made for the person the [accessToken] names. */
  cliCode: (accessToken: string) =>
    axios
      .post<{ code: string }>(`${API_URL}/api/auth/cli-code`, null, { headers: { Authorization: `Bearer ${accessToken}` } })
      .then((r) => r.data.code),
};

/** The refusal's code of a failed account call; undefined for anything else. */
export function refusalCode(error: unknown): AccountRefusalCode | undefined {
  if (!axios.isAxiosError(error)) return undefined;
  const code = (error.response?.data as { code?: unknown } | undefined)?.code;
  return typeof code === "string" ? (code as AccountRefusalCode) : undefined;
}

/** The status of a failed API call; undefined when there was no answer. */
export function statusOf(error: unknown): number | undefined {
  return axios.isAxiosError(error) ? error.response?.status : undefined;
}

/** The field errors of a 400 the server's validation answered (`{errors: {field: message}}`). */
export function fieldErrors(error: unknown): Record<string, string> {
  if (!axios.isAxiosError(error) || error.response?.status !== 400) return {};
  const errors = (error.response.data as { errors?: unknown } | undefined)?.errors;
  return errors && typeof errors === "object" ? (errors as Record<string, string>) : {};
}

/** "Too many attempts — try again in N seconds." for a 429, from its `Retry-After`; undefined for anything else. */
export function tooManyAttempts(error: unknown): string | undefined {
  if (!axios.isAxiosError(error) || error.response?.status !== 429) return undefined;
  const seconds = Number(error.response.headers["retry-after"] ?? 60);
  return `Too many attempts — try again in ${Number.isFinite(seconds) ? seconds : 60} seconds.`;
}

/** Why [password] cannot be a new password — 12 to 64 characters, at most 72 bytes — as the server checks it; null when it can. */
export function passwordProblem(password: string): string | null {
  if (password.length < 12) return "At least 12 characters";
  if (password.length > 64) return "At most 64 characters";
  if (new TextEncoder().encode(password).length > 72) return "At most 72 bytes: use fewer accented letters or symbols";
  return null;
}

/**
 * The token of the link that opened this page, read once as it opens and taken out of the address bar at once, leaving
 * [path]. It comes in the fragment (`#token=…`), which a browser never sends: no server's access log holds it.
 */
export function takeLinkToken(path: string): string {
  const token = new URLSearchParams(window.location.hash.slice(1)).get("token") ?? "";
  window.history.replaceState({}, "", path);
  return token;
}

/** How each sign-in service is named on the page. */
export const PROVIDER_NAMES: Record<SignInProvider, string> = { GOOGLE: "Google", GITHUB: "GitHub", ATLASSIAN: "Atlassian" };

/** The portal's sign-in with [provider]: the browser leaves for the service and comes back to `/oauth2/callback`. */
export function providerSignInUrl(provider: SignInProvider): string {
  return `${API_URL}/oauth2/authorization/${provider.toLowerCase()}`;
}

/** [path] on the API's host — the same as the page's in production, another in local development. */
export function apiAddress(path: string): string {
  return `${API_URL}${path}`;
}

/** [provider] as the address names it (`?provider=github`), or undefined for anything else. */
export function providerOf(value: string | null): SignInProvider | undefined {
  const upper = value?.toUpperCase();
  return upper === "GOOGLE" || upper === "GITHUB" || upper === "ATLASSIAN" ? upper : undefined;
}

/**
 * Why the sign-in page was sent back with `?error=` [error], in words — the page shows it, and the CLI's loopback is told
 * it when the CLI started the sign-in. [domains] is what `domainRefusal` says of the domains this portal lets in.
 */
export function signInErrorText(error: string, domains: string, provider?: SignInProvider): string | undefined {
  const service = provider ? PROVIDER_NAMES[provider] : "That service";
  switch (error) {
    case "domain_not_allowed":
      return domains;
    case "disabled":
      return "Your account is disabled. Contact your manager.";
    case "signup_closed":
      return "Cruise isn't open for new accounts yet.";
    case "unverified":
      return "Google hasn't verified this email address. Verify it with Google, or sign in with your password.";
    case "google_not_authoritative":
      return "If your organization uses Google Workspace, continue with that account; otherwise sign in with your email and password — Create an account or Forgot password? sets one.";
    case "google_account_changed":
      return "This address now belongs to another Google account than the one that signs in to your Cruise account. Sign in with your password — Forgot password? sets one and lets Google sign you in again — or ask a platform admin.";
    case "sign_in_failed":
      return "Signing in failed on Cruise's side — try again in a moment.";
    case "no_email":
      return `${service} didn't share an email address with Cruise. Sign in another way.`;
    case "github_unverified":
      return "Your GitHub account has no verified primary email. Verify one in GitHub's email settings, then try again.";
    case "cannot_confirm_email":
      return `Cruise can't confirm this address by email right now. If you already have an account, sign in the way you usually do and link ${service} on My profile → Sign-in methods; otherwise continue with Google or GitHub.`;
    case "use_google":
      return `This is a company address: it signs in with its Google Workspace account. Continue with Google — then link ${service} on My profile → Sign-in methods to use it next time.`;
    case "provider_failed":
      return `Signing in with ${service} didn't finish. Try again.`;
    case "confirm_expired":
      return `That link has expired or was opened in another browser. Continue with ${service} again to get a new one.`;
    default:
      return undefined;
  }
}
