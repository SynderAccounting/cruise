import { useEffect } from "react";
import { useBlocker } from "react-router-dom";

/**
 * Keeps unsaved changes from being lost: another page of the portal (a link, Back, a project switch) waits for an answer,
 * and closing or reloading the tab gets the browser's own question. Moving between sections of the page is not leaving.
 */
export function useLeaveGuard(dirty: boolean) {
  const blocker = useBlocker(({ currentLocation, nextLocation }) => dirty && currentLocation.pathname !== nextLocation.pathname);
  useEffect(() => {
    if (!dirty) return;
    const ask = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = "";
    };
    window.addEventListener("beforeunload", ask);
    return () => window.removeEventListener("beforeunload", ask);
  }, [dirty]);
  return blocker;
}
