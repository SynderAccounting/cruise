import { useState } from "react";
import { FolderKanban, Trash2 } from "lucide-react";
import { CollectionProjectsDialog } from "../CollectionProjects";
import type { SkillCollection } from "../types";
import { CardAction } from "./CardAction";

/** Projects on a collection's card: opens which projects it is for, to change them. */
export function ProjectsAction({ collection, refusal }: { collection: SkillCollection; refusal: string | null }) {
  const [choosing, setChoosing] = useState(false);
  return (
    <>
      <CardAction label={`Projects of ${collection.name}`} refusal={refusal} onClick={() => setChoosing(true)}>
        <FolderKanban className="h-3.5 w-3.5" aria-hidden="true" />
        Projects
      </CardAction>
      {choosing && <CollectionProjectsDialog collection={collection} onClose={() => setChoosing(false)} />}
    </>
  );
}

/** Remove on a collection's card: [onRemove] asks first, given the button for the focus to come back to. */
export function RemoveAction({ collection, refusal, onRemove }: { collection: SkillCollection; refusal: string | null; onRemove: (from: HTMLElement) => void }) {
  return (
    <CardAction label={`Remove ${collection.name}`} refusal={refusal} danger onClick={onRemove}>
      <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
      Remove
    </CardAction>
  );
}
