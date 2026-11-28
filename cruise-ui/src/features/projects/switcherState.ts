import { create } from "zustand";

/** Whether the project switcher's list is open: the sidebar's button opens it, and so does a page that sends the person there. */
export const useProjectSwitcher = create<{ open: boolean; setOpen: (open: boolean) => void }>((set) => ({
  open: false,
  setOpen: (open) => set({ open }),
}));
