import { useEffect } from "react";

const DEFAULT_TITLE = "Cruise";

/**
 * Sets document.title to `title` while the calling component is mounted and
 * restores the default app title on unmount. Pass null/undefined/empty for
 * the default title.
 */
export function useDocumentTitle(title?: string | null) {
  useEffect(() => {
    document.title = title || DEFAULT_TITLE;
    return () => {
      document.title = DEFAULT_TITLE;
    };
  }, [title]);
}
