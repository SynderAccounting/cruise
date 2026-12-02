import axios, { type AxiosRequestConfig } from "axios";
import { useAuth } from "../hooks/useAuth";
import { useToast } from "../hooks/useToast";
import { NO_ORGANIZATION_ACCESS, NO_PROJECT_ACCESS, orgAccessLost, projectAccessLost } from "./projectAccess";

const API_URL = import.meta.env.VITE_API_URL || "";
// Refresh 30s early to absorb clock skew and network RTT.
const EXPIRY_SKEW_MS = 30_000;

/** The code the server refuses a person in no organization with, on anything but their own account. */
const NOT_A_MEMBER = "NOT_A_MEMBER";

/**
 * A fresh token changes nothing about these refusals — they follow from who the person is and where they belong, not from
 * an expired session — so retrying after a refresh would just repeat the same 403 or 409 (and, for a POST, repeat its
 * side effects for nothing), and never signs the person out.
 */
const NO_REFRESH_RETRY = new Set([
  NOT_A_MEMBER,
  "EMAIL_NOT_VERIFIED",
  "WRONG_ACCOUNT",
  NO_ORGANIZATION_ACCESS,
  "AMBIGUOUS_PROJECT",
  "ORG_NOT_ACTIVE",
  "ORGANIZATION_LIMIT",
  "SHARED_ACCOUNT",
  // What a project's Lead may not change on its People page.
  "LEAD_ACCESS",
  "LEAD_ROLES",
  // What a demo account may only look at: a shared account, whose sessions must not refresh on every refusal.
  "DEMO_ACCOUNT",
  // Who may see and change the organization's skills and a project's: its managers, and the project's editors.
  "NO_ORGANIZATION",
  "NO_PROJECT",
  "NOT_MANAGER",
  "NOT_PROJECT_EDITOR",
]);

export const apiClient = axios.create({
  baseURL: API_URL,
  headers: {
    "Content-Type": "application/json",
  },
});

/**
 * What anybody may call before signing in — signing in, the sign-in screen's options, the code a Google sign-in hands
 * back, making an account and its mailed links: sent with no token, and a refusal there (a wrong password, a closed
 * sign-up) is no expired session to refresh. A stale token in this browser must not hold up the Google sign-in's code.
 */
const PUBLIC_PATHS = [
  "/api/auth/login",
  "/api/auth/refresh",
  "/api/auth/options",
  "/api/auth/oauth2/exchange",
  "/api/auth/signup",
  "/api/auth/email/",
  "/api/auth/password/",
  "/api/invitations/preview",
];

function isPublic(url: string | undefined): boolean {
  return !!url && PUBLIC_PATHS.some((path) => url.includes(path));
}

// ---- Token helpers ---------------------------------------------------------

function decodeExp(jwt: string): number | null {
  try {
    const payload = jwt.split(".")[1];
    const json = atob(payload.replace(/-/g, "+").replace(/_/g, "/"));
    const { exp } = JSON.parse(json);
    return typeof exp === "number" ? exp * 1000 : null;
  } catch {
    return null;
  }
}

function isExpired(jwt: string | null, skewMs = EXPIRY_SKEW_MS): boolean {
  if (!jwt) return true;
  const expMs = decodeExp(jwt);
  return expMs === null ? false : Date.now() >= expMs - skewMs;
}

// ---- Single-flight refresh + redirect --------------------------------------

let refreshInFlight: Promise<string | null> | null = null;
let networkToastShownAt = 0;
let loggingOut = false;

function redirectToLogin() {
  if (loggingOut) return;
  loggingOut = true;
  useAuth.getState().logout();
  const path = window.location.pathname;
  if (!path.startsWith("/login")) {
    window.location.href = "/login?expired=1";
  }
}

function notifyNetworkError() {
  const now = Date.now();
  if (now - networkToastShownAt < 10_000) return;
  networkToastShownAt = now;
  useToast.getState().add({
    type: "error",
    title: "Server unavailable",
    message: "Can't reach the API. Retrying when you refresh or make another action.",
  });
}

async function refreshTokens(): Promise<string | null> {
  if (refreshInFlight) return refreshInFlight;

  const refreshToken = useAuth.getState().refreshToken;
  if (!refreshToken || isExpired(refreshToken, 0)) {
    redirectToLogin();
    return null;
  }

  refreshInFlight = (async () => {
    try {
      const { data } = await axios.post(`${API_URL}/api/auth/refresh`, { refreshToken });
      useAuth.getState().setTokens(data.accessToken, data.refreshToken);
      return data.accessToken as string;
    } catch (err) {
      // Only a refusal of the refresh token itself ends the session. A rate limit (429) or a server failure does not:
      // the token is still good, and the next call refreshes again.
      const status = axios.isAxiosError(err) ? err.response?.status : undefined;
      const isAuthError = status !== undefined && status < 500 && status !== 429;
      if (isAuthError) {
        redirectToLogin();
      }
      return null;
    } finally {
      refreshInFlight = null;
    }
  })();

  return refreshInFlight;
}

/**
 * The access token to present now: the stored one, or — when it has expired or is about to — a fresh one, from the
 * same single-flight refresh every API call shares. Null when there is none to be had; a refresh the portal refused has
 * sent the browser to the login page by then.
 */
export async function freshAccessToken(): Promise<string | null> {
  const token = useAuth.getState().accessToken;
  if (token && isExpired(token)) return refreshTokens();
  return token;
}

// ---- Interceptors ----------------------------------------------------------

apiClient.interceptors.request.use(async (config) => {
  // Skip auth for the refresh endpoint itself, and for what anybody may call before signing in.
  if (isPublic(config.url)) {
    return config;
  }

  // Proactive refresh: if access token is about to expire, block the request
  // until we have a fresh one (single-flight — parallel requests share one refresh call).
  const token = await freshAccessToken();

  if (token) {
    config.headers.Authorization = `Bearer ${token}`;
  }

  // This tab's organization and project, the ones its address names. On an organization's own pages no project is, and the
  // server runs the call in the person's last project there, else the oldest they reach in it; outside an organization's
  // pages neither is. A request that names its own (My profile leaving one organization of several) keeps it.
  const { currentOrgId, currentProjectId } = useAuth.getState();
  if (currentOrgId && !config.headers["X-Cruise-Org"]) {
    config.headers["X-Cruise-Org"] = currentOrgId;
  }
  if (currentProjectId && !config.headers["X-Cruise-Project"]) {
    config.headers["X-Cruise-Project"] = currentProjectId;
  }
  return config;
});

apiClient.interceptors.response.use(
  (response) => response,
  async (error) => {
    const originalRequest = error.config as (AxiosRequestConfig & { _retry?: boolean }) | undefined;

    // Network Error / backend offline: show a toast, do NOT log the user out.
    // error.response undefined means the request never got a response.
    if (!error.response) {
      notifyNetworkError();
      return Promise.reject(error);
    }

    const status = error.response.status;
    const errorCode = (error.response.data as { code?: unknown } | undefined)?.code;

    // A project out of the person's reach is no expired session: a refresh would change nothing. The tab's project is gone
    // from under its page, and ProjectScope takes the tab to one they still reach.
    if (status === 403 && errorCode === NO_PROJECT_ACCESS) {
      projectAccessLost("call");
      return Promise.reject(error);
    }

    // Nor is an organization the person no longer belongs to: OrgScope reads them again and takes the tab elsewhere.
    // The same goes for a removal from it, or its suspension, while a page of it is open.
    if (
      status === 403 &&
      (errorCode === NO_ORGANIZATION_ACCESS || errorCode === NOT_A_MEMBER || errorCode === "ORG_NOT_ACTIVE") &&
      (errorCode === NO_ORGANIZATION_ACCESS || useAuth.getState().currentOrgId)
    ) {
      orgAccessLost();
      return Promise.reject(error);
    }

    // A person in no organization at all, or with an unverified address, is refused the same way on every such call — and
    // so is a call no token changes the answer to: refreshing and retrying would just repeat the same 403 or 409.
    if ((status === 403 || status === 409) && typeof errorCode === "string" && NO_REFRESH_RETRY.has(errorCode)) {
      return Promise.reject(error);
    }

    // A 401 or 403 from the public endpoints means bad credentials or a refusal of the form, not an expired session —
    // refreshing and retrying there would log the user out mid-login, or send a stranger to "session expired".
    const isAuthEndpoint = isPublic(originalRequest?.url);

    if ((status === 401 || status === 403) && originalRequest && !originalRequest._retry && !isAuthEndpoint) {
      originalRequest._retry = true;
      const newToken = await refreshTokens();
      if (newToken) {
        originalRequest.headers = {
          ...(originalRequest.headers ?? {}),
          Authorization: `Bearer ${newToken}`,
        };
        return apiClient(originalRequest);
      }
    }

    return Promise.reject(error);
  }
);
