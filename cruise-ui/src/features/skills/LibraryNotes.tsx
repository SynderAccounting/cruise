import { installBlocker } from "./library";
import { Note } from "./phases/parts";
import type { SkillLibrary } from "./types";

/**
 * Above the library, what holds for all of it: Claude Code is not set up — so nothing is read or installed until it is, and
 * where to fix it — and, while sessions run outside the session sandbox, that a collection's projects limit what a project
 * picks, not what its sessions can read.
 */
export function LibraryNotes({ library }: { library: SkillLibrary }) {
  const blocker = installBlocker(library);
  if (!blocker && library.sandboxOn) return null;
  return (
    <div className="flex flex-col gap-2">
      {blocker && <Note>{blocker}</Note>}
      {!library.sandboxOn && (
        <Note>
          The session sandbox is off: a session can read every collection's files, so Chosen projects limits which skills a project picks, not what its
          sessions can read.
        </Note>
      )}
    </div>
  );
}
