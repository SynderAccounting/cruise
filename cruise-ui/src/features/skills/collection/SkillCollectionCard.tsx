import { fromSource } from "../library";
import type { LibrarySkill, SkillCollection } from "../types";
import { CollectionSkillsTable } from "./CollectionSkillsTable";
import { CollectionSummary } from "./CollectionSummary";
import { ProjectsAction, RemoveAction } from "./CollectionActions";
import { UpdateFromSource, UploadNewArchive } from "./UpdateActions";
import { UpdatePreviewDialog } from "./UpdatePreviewDialog";
import { useUpdateFlow } from "./useUpdateFlow";

/**
 * One collection of the library: its head — where it came from, who installed it, what it is for, what to know about it —
 * then Update (a GitHub or plugin collection: read again at its newest commit, "Update to commit …" once a check found a
 * newer one; an archive: Upload a new .zip in its place), which shows what the update would change before it applies,
 * Projects and Remove, why an update failed when one did, and its skills in a table, each with its marks. [refusal]: why
 * this person may not change the library.
 */
export function SkillCollectionCard({
  collection,
  skills,
  refusal,
  onRemove,
}: {
  collection: SkillCollection;
  /** The skills the table lists: all of the collection's, or those a search leaves. */
  skills: LibrarySkill[];
  refusal: string | null;
  onRemove: (from: HTMLElement) => void;
}) {
  const update = useUpdateFlow(collection, refusal);
  const headingId = `skill-collection-${collection.id}`;
  return (
    <section aria-labelledby={headingId} className="overflow-hidden rounded-xl border border-gray-200 bg-surface">
      <header className="flex flex-wrap items-start justify-between gap-3 border-b border-gray-100 bg-surface-2 px-4 py-3 tablet:px-5">
        <CollectionSummary collection={collection} headingId={headingId} />
        <div className="flex flex-wrap items-center gap-2">
          {fromSource(collection) ? (
            <UpdateFromSource collection={collection} refusal={refusal} update={update} />
          ) : (
            <UploadNewArchive collection={collection} refusal={refusal} update={update} />
          )}
          <ProjectsAction collection={collection} refusal={refusal} />
          <RemoveAction collection={collection} refusal={refusal} onRemove={onRemove} />
        </div>
        {update.problem && (
          <p role="alert" className="basis-full whitespace-pre-line text-sm text-red-700">
            {update.problem}
          </p>
        )}
      </header>
      {collection.skills.length === 0 ? (
        <p className="px-4 py-4 text-sm text-gray-600 tablet:px-5">No skill was found in it: a skill is a folder with a SKILL.md.</p>
      ) : (
        <CollectionSkillsTable collectionId={collection.id} name={collection.name} skills={skills} refusal={refusal} />
      )}
      <UpdatePreviewDialog collection={collection} update={update} />
    </section>
  );
}
