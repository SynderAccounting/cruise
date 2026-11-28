import { lazy, type ComponentType } from "react";

/** When the page last reloaded itself for a missing piece of code — so it does that once, not in a loop. */
const RELOADED_AT = "cruise-chunk-reload";
const RELOAD_GUARD_MS = 60_000;

/** Notes a reload now, unless one was made within the last minute or there is nowhere to note it: then no reload. */
function mayReload(): boolean {
  try {
    const last = Number(sessionStorage.getItem(RELOADED_AT) ?? 0);
    if (Date.now() - last <= RELOAD_GUARD_MS) return false;
    sessionStorage.setItem(RELOADED_AT, String(Date.now()));
    return true;
  } catch {
    // No session storage (a private window may refuse it): a reload could not be told from the next one.
    return false;
  }
}

/**
 * A page, or a part of one (a tab, a dialog), whose code is downloaded when it is first shown, not with the rest of the
 * portal: the first screen downloads only what it shows. [load] imports the module and picks the component out of it.
 * Every lazily loaded component goes through here.
 *
 * A browser tab left open across a release asks for the old release's file, which the server no longer has: the page then
 * reloads once to get the new release — and, should that fail too, lets the error page say so.
 */
export function lazyPage<P extends object>(load: () => Promise<ComponentType<P>>) {
  return lazy(async () => {
    try {
      return { default: await load() };
    } catch (error) {
      if (!mayReload()) throw error;
      window.location.reload();
      // Nothing to show until the reload replaces the page.
      return new Promise<never>(() => {});
    }
  });
}
