import { useEffect, useState } from "react";

export type ShellMode = "phone" | "tablet" | "desktop";

/** The widths where the shell changes form — the same as `--breakpoint-tablet` / `--breakpoint-desktop` in index.css. */
const TABLET_QUERY = "(min-width: 700px)";
const DESKTOP_QUERY = "(min-width: 1100px)";

function current(): ShellMode {
  if (typeof window === "undefined" || !window.matchMedia) return "desktop";
  if (window.matchMedia(DESKTOP_QUERY).matches) return "desktop";
  return window.matchMedia(TABLET_QUERY).matches ? "tablet" : "phone";
}

/**
 * Which form the shell takes at this window's width: sidebar, icon rail or top bar. Decided in script, not by CSS alone, so
 * each part (the project switcher among them) is mounted once — a hidden second copy would keep listening for clicks.
 */
export function useShellMode(): ShellMode {
  const [mode, setMode] = useState<ShellMode>(current);
  useEffect(() => {
    const queries = [window.matchMedia(TABLET_QUERY), window.matchMedia(DESKTOP_QUERY)];
    const update = () => setMode(current());
    queries.forEach((query) => query.addEventListener("change", update));
    return () => queries.forEach((query) => query.removeEventListener("change", update));
  }, []);
  return mode;
}
