import { AUTH_STORAGE_KEY, useAuth, type StoredAuth } from "./hooks/useAuth";
import { ACCOUNT_ROUTES } from "./routes";

/*
 * A change of the account a tab works for — a sign-out, a sign-in, a switch to another account — loads the page it leads
 * to afresh. What the tab held for the account before (the cached answers, the live connection, what the stores keep in
 * memory, an unsaved draft) goes with the old page, so nothing of one account ever shows to the next. Only the tokens and
 * the person are kept, in the browser's storage, and those are the new account's.
 *
 * Every tab of the browser shares that storage: an account changed in another tab loads this one afresh too, and so does a
 * page the browser brings back from its back-forward cache after a change.
 */

/** The sign-in page, saying the session expired. */
export const SESSION_EXPIRED = `${ACCOUNT_ROUTES.signIn}?expired=1`;

/** Whether this page is on its way out to a fresh one: nothing should send it elsewhere, or sign out again, meanwhile. */
let leaving = false;

export function isLeaving(): boolean {
  return leaving;
}

/** Opens [to] as a new page: nothing of this one is kept. */
export function openAfresh(to: string, { replace = false }: { replace?: boolean } = {}): void {
  leaving = true;
  if (replace) window.location.replace(to);
  else window.location.assign(to);
}

/** Signs the person out, here and on the server, and opens [to] afresh: the sign-in page unless another is named. */
export function signOut(to: string = ACCOUNT_ROUTES.signIn): void {
  // Before the tokens go: a page that sends whoever has none to the sign-in page must not race the fresh one.
  leaving = true;
  useAuth.getState().logout();
  openAfresh(to);
}

/** The tokens and the person another tab left in the shared storage; undefined when the entry cannot be read. */
function storedAuth(raw: string | null): Partial<StoredAuth> | undefined {
  if (raw === null) return {};
  try {
    return (JSON.parse(raw) as { state?: Partial<StoredAuth> }).state ?? {};
  } catch {
    return undefined;
  }
}

/**
 * Loads this tab afresh for the account [stored]: nobody signed in opens this address again, signed out — a page of the
 * app goes on to the sign-in page; a person opens their own start page. What the page shows is hidden at once: it may be
 * the account's before, and the next page takes a moment to come.
 */
function reopenFor(stored: Partial<StoredAuth>): void {
  document.documentElement.style.visibility = "hidden";
  if ((stored.refreshToken ?? null) === null) window.location.reload();
  else openAfresh("/", { replace: true });
}

/**
 * Follows the account [stored] in the shared storage. The same person's new tokens are taken at once: a refresh token is
 * used once, and refreshing later with the used one would end the session for every tab. Any other change — a sign-out
 * there, another person, or a person not read yet — loads this tab afresh ([reopenFor]).
 */
function follow(stored: Partial<StoredAuth>): void {
  const here = useAuth.getState();
  const accessToken = stored.accessToken ?? null;
  const refreshToken = stored.refreshToken ?? null;
  if (accessToken === here.accessToken && refreshToken === here.refreshToken) return;
  if (refreshToken !== null && here.refreshToken !== null && here.user !== null && stored.user?.id === here.user.id) {
    useAuth.setState({ accessToken, refreshToken });
    return;
  }
  reopenFor(stored);
}

/**
 * A page brought back from the back-forward cache shows what it showed when it was left. One left signed out may still
 * show the account it signed out of: it loads afresh whatever the storage holds now. Any other follows the storage.
 */
function restored(stored: Partial<StoredAuth>): void {
  const here = useAuth.getState();
  if (here.accessToken === null && here.refreshToken === null) reopenFor(stored);
  else follow(stored);
}

if (typeof window !== "undefined") {
  window.addEventListener("storage", (event) => {
    if (event.key !== AUTH_STORAGE_KEY) return;
    const stored = storedAuth(event.newValue);
    // An entry this tab cannot read leaves it as it is.
    if (stored) follow(stored);
  });
  window.addEventListener("pageshow", (event) => {
    if (!event.persisted) return;
    let raw: string | null;
    try {
      raw = localStorage.getItem(AUTH_STORAGE_KEY);
    } catch {
      // No storage to read: whatever the page shows may be another account's.
      raw = null;
    }
    restored(storedAuth(raw) ?? {});
  });
}
