import { create } from "zustand";

/** One result of the ⌘K search: what it is called, where it lives, its value, and what picking it does. */
export interface CommandItem {
  /** Unique across every group: cmdk keys the selection by it. */
  id: string;
  title: string;
  /** Where it lives: "Project › Jira › Sync". */
  path?: string;
  /** Its current value, shown on the right ("On", "13 repositories"). */
  value?: string;
  icon: "page" | "section" | "setting";
  /** Lower is better: 0 a section or page by name, 1 a name that starts with the query … 5 a match in its help. */
  rank: number;
  run: () => void;
}

export interface CommandGroup {
  heading: string;
  items: CommandItem[];
  /** Its results are still on their way: the group shows a word on it instead. */
  loading?: boolean;
}

/** What a part of the portal adds to the search: its groups for [query] (lower-cased and trimmed; empty when nothing is typed). */
export type CommandSource = (query: string) => CommandGroup[];

/** Whether the ⌘K search is open: the shell's buttons, the shortcut and a page's own search box all open the same one. */
export const useCommandPalette = create<{ open: boolean; setOpen: (open: boolean) => void }>((set) => ({
  open: false,
  setOpen: (open) => set({ open }),
}));

/** The shortcut as this device writes it: ⌘K on a Mac, iPhone or iPad, Ctrl K elsewhere. */
export function shortcutLabel(): string {
  if (typeof navigator === "undefined") return "Ctrl K";
  const platform = (navigator as Navigator & { userAgentData?: { platform?: string } }).userAgentData?.platform ?? navigator.platform ?? "";
  return /mac|iphone|ipad/i.test(platform || navigator.userAgent) ? "⌘K" : "Ctrl K";
}

/** How [text] answers [query]: 1 it starts with it, 2 it contains it, -1 not at all. */
export function nameRank(text: string, query: string): number {
  const at = text.toLowerCase().indexOf(query);
  return at === 0 ? 1 : at > 0 ? 2 : -1;
}
