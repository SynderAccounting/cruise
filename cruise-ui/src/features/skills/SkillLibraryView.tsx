import { useState, type ReactNode } from "react";
import { Sparkles } from "lucide-react";
import { ViewStatus } from "@/features/settings/ViewStatus";
import { useAuth, useCurrentMembership } from "@/shared/hooks/useAuth";
import { DEMO_REFUSAL, DEMO_ROLE } from "@/shared/roles";
import { TableSkeleton } from "@/shared/ui/Skeleton";
import { CheckUpdatesButton, CheckUpdatesResult } from "./CheckForUpdates";
import { RemoveCollectionDialog } from "./collection/RemoveCollectionDialog";
import { useCheckForUpdates, useSkillLibrary } from "./hooks";
import { InstallSkillButton } from "./install/InstallSkillButton";
import { InstallSkillDialog } from "./install/InstallSkillDialog";
import { LibraryCollections } from "./LibraryCollections";
import { fromSource, installBlocker } from "./library";
import { LibraryNotes } from "./LibraryNotes";
import type { SkillCollection } from "./types";

/**
 * The organization's library of skills, as its section of Organization settings shows it — a page its managers alone open:
 * [intro] beside Check for updates and Install skill, what holds for the whole library, then a collection at a time, each
 * with its skills, the project phases that use them, and whether they are installed. Its managers install a collection from
 * a public GitHub repository, a Claude Code plugin or a .zip after reading what it holds, check its sources for newer
 * commits, update one after reading what the update would change — a GitHub or plugin one at its newest commit, an archive
 * from a new .zip — and remove one.
 * Install waits for Claude Code to be set up, and says so; a demo account, which changes nothing, finds the controls off,
 * and they say why. The parts follow each other as siblings, for the section that holds them to space.
 */
export function SkillLibraryView({ intro }: { intro: ReactNode }) {
  const organization = useCurrentMembership()?.name ?? "the organization";
  const demo = useAuth((s) => s.hasRole(DEMO_ROLE));
  const refusal = demo ? DEMO_REFUSAL : null;
  const { data: library, error, refetch } = useSkillLibrary();
  const check = useCheckForUpdates();
  const [installing, setInstalling] = useState(false);
  const [removing, setRemoving] = useState<{ collection: SkillCollection; from: HTMLElement } | null>(null);
  const empty = library !== undefined && library.collections.length === 0;
  // Check for updates reads the sources a collection is read again from; an archive has none.
  const checkable = library?.collections.some(fromSource) ?? false;
  // Reading and installing a source wait for Claude Code; updating, removing and the rest do not.
  const installRefusal = refusal ?? installBlocker(library);

  return (
    <>
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0 max-w-2xl">{intro}</div>
        {library && !empty && (
          <div className="flex flex-wrap items-center gap-2">
            {checkable && <CheckUpdatesButton check={check} refusal={refusal} />}
            <InstallSkillButton refusal={installRefusal} onInstall={() => setInstalling(true)} />
          </div>
        )}
      </div>

      {library && checkable && <CheckUpdatesResult check={check} collections={library.collections} />}

      {refusal && (
        <p role="status" className="rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
          {refusal}
        </p>
      )}

      {!library ? (
        error ? (
          <ViewStatus error={error} retry={() => void refetch()} what="the skills" />
        ) : (
          <TableSkeleton rows={4} cols={3} />
        )
      ) : (
        <>
          <LibraryNotes library={library} />
          {empty ? (
            <EmptyLibrary refusal={installRefusal} onInstall={() => setInstalling(true)} />
          ) : (
            <LibraryCollections library={library} organization={organization} refusal={refusal} onRemove={(collection, from) => setRemoving({ collection, from })} />
          )}
        </>
      )}

      {installing && <InstallSkillDialog taken={(library?.collections ?? []).map((collection) => collection.name)} onClose={() => setInstalling(false)} />}
      {removing && <RemoveCollectionDialog collection={removing.collection} returnFocus={removing.from} onClose={() => setRemoving(null)} />}
    </>
  );
}

/** No collection yet: what the library is for, and Install skill. */
function EmptyLibrary({ refusal, onInstall }: { refusal: string | null; onInstall: () => void }) {
  return (
    <div className="flex flex-col items-center gap-3 rounded-xl border border-dashed border-gray-300 bg-surface px-6 py-10 text-center">
      <span aria-hidden="true" className="grid h-10 w-10 place-items-center rounded-full bg-gray-100 text-gray-500">
        <Sparkles className="h-5 w-5" />
      </span>
      <div>
        <p className="text-base font-semibold text-gray-900">No skills yet</p>
        <p className="mt-1 max-w-md text-sm text-gray-600">
          Install a collection from a public GitHub repository — gstack and superpowers install this way — or the skills of a Claude Code plugin from a
          marketplace, or upload a .zip of your team's own.
        </p>
      </div>
      <InstallSkillButton refusal={refusal} onInstall={onInstall} />
    </div>
  );
}
