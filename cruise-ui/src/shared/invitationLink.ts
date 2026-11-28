/**
 * Keeps an invitation's token for this tab while its addressee signs in or signs up: `/invite` saves
 * the token it read from the link's fragment here, so `OAuth2CallbackPage` and `SignInForm` can send the browser back
 * to `/invite` once they are done, the way `cruise-cli-login` keeps a CLI sign-in's state across the same trip. 30
 * minutes, per tab (`sessionStorage`); cleared after an accept or a decline, or whenever `/invite` meets a token that
 * no longer answers.
 */
const STORAGE_KEY = "cruise-invitation";
const TTL_MS = 30 * 60 * 1000;

interface StoredInvitation {
  token: string;
  savedAt: number;
}

export function saveInvitationToken(token: string): void {
  try {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ token, savedAt: Date.now() } satisfies StoredInvitation));
  } catch {
    // Storage blocked: this load still has the token in memory; a detour through sign-in just won't find its way back.
  }
}

/** The saved token, if any and no older than 30 minutes; left in place (read again after a sign-in redirect). */
export function peekInvitationToken(now: number = Date.now()): string | null {
  let raw: string | null = null;
  try {
    raw = sessionStorage.getItem(STORAGE_KEY);
  } catch {
    return null;
  }
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as Partial<StoredInvitation>;
    if (typeof parsed.token !== "string" || typeof parsed.savedAt !== "number") return null;
    if (now - parsed.savedAt > TTL_MS) return null;
    return parsed.token;
  } catch {
    return null;
  }
}

/** Whether a sign-in or sign-up should return to `/invite` once it is done, instead of its usual landing page. */
export function hasPendingInvitation(): boolean {
  return peekInvitationToken() !== null;
}

export function clearInvitationToken(): void {
  try {
    sessionStorage.removeItem(STORAGE_KEY);
  } catch {
    // Nothing to clear if storage is blocked.
  }
}
