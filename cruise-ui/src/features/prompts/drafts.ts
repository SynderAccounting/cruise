import { create } from "zustand";
import { useAuth } from "@/shared/hooks/useAuth";

/** A prompt being edited and not saved yet. */
export interface PromptDraft {
  text: string;
  /**
   * The level's own version when the edit began — null when it had none: what Save sends as `baseVersion`, so a version
   * somebody saved meanwhile is refused (409) instead of overwritten.
   */
  baseVersion: number | null;
  /** Whether it says anything the saved text does not — not just a blank line more at an end, which the server drops. */
  changed: boolean;
}

/**
 * The prompts' unsaved drafts, by `{level}:{project}:{key}`. Kept for this tab's life, not on the card, so that moving to
 * another tab of the page — or another page — loses none of them: back on the card, the draft is still there, until
 * Save or Cancel. Never stored: leaving the portal with one asks first.
 */
export const usePromptDrafts = create<{
  drafts: Record<string, PromptDraft>;
  put: (id: string, draft: PromptDraft | null) => void;
}>((set) => ({
  drafts: {},
  put: (id, draft) =>
    set((state) => {
      if (!draft && !(id in state.drafts)) return state;
      const drafts = { ...state.drafts };
      if (draft) drafts[id] = draft;
      else delete drafts[id];
      return { drafts };
    }),
}));

/** Drops draft [id] — after a save or a reset of its prompt, wherever the person is by then. */
export function dropPromptDraft(id: string | undefined) {
  if (id) usePromptDrafts.getState().put(id, null);
}

/** The browser's own "Leave site? Changes you made may not be saved." */
const warnBeforeLeaving = (event: BeforeUnloadEvent) => {
  event.preventDefault();
  event.returnValue = "";
};

// Closing or reloading the tab with a draft that changes something asks first, whichever page is open by then.
let warning = false;
usePromptDrafts.subscribe(({ drafts }) => {
  const any = Object.values(drafts).some((draft) => draft.changed);
  if (any && !warning) window.addEventListener("beforeunload", warnBeforeLeaving);
  if (!any && warning) window.removeEventListener("beforeunload", warnBeforeLeaving);
  warning = any;
});

// Signing out drops them: whoever signs in next in this tab starts from the saved texts.
useAuth.subscribe((state, before) => {
  if (before.user && !state.user) usePromptDrafts.setState({ drafts: {} });
});
