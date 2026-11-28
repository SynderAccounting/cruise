import { useEffect } from "react";
import { useCommandPalette } from "./commands";

/**
 * Another modal on screen: a Radix dialog (the side panel, the drawer, "Leave settings?") or one of the portal's own with
 * aria-modal. The project switcher's popover is not one.
 */
const OPEN_MODAL = '[role="dialog"][data-state="open"], [role="alertdialog"], [aria-modal="true"]';

/**
 * ⌘K (Ctrl K off a Mac) opens the search from anywhere in the shell, and closes it again. Not over another modal: that
 * one has the person's answer pending ("Leave settings?" holds a navigation, and a page picked here would replace it).
 */
export function useCommandShortcut() {
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (!(event.metaKey || event.ctrlKey) || event.altKey || event.shiftKey || event.key.toLowerCase() !== "k") return;
      const { open, setOpen } = useCommandPalette.getState();
      if (!open && document.querySelector(OPEN_MODAL)) return;
      event.preventDefault();
      setOpen(!open);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
}
