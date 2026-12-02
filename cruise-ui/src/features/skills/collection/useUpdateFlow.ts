import { useState } from "react";
import { apiErrorCode, apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import { usePreviewUpdate, useUpdateSkillCollection } from "../hooks";
import { shortCommit } from "../library";
import { SOURCE_CHANGED, type SkillCollection } from "../types";

/** The update being looked at: a new .zip for an archive, none for a source read again; [from] has the focus back after. */
interface Opened {
  file?: File;
  from: HTMLElement | null;
}

/**
 * A collection's update as its card runs it. Update — or a new .zip chosen — reads what the update would change and shows it
 * ([open]); the update then applies exactly that: a GitHub or plugin collection the commit read — refused when its source
 * has moved on since ([moved]), and Read again reads it as it is now — an archive the file read. A toast says what came
 * of it; a refusal stays in place, as the server words it, for another try; why a file will not do ([problem]) stays on
 * the card. [refusal]: why this person may not change the library.
 */
export function useUpdateFlow(collection: SkillCollection, refusal: string | null) {
  const preview = usePreviewUpdate();
  const update = useUpdateSkillCollection();
  const [open, setOpen] = useState<Opened | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [moved, setMoved] = useState(false);

  const read = (file?: File) => {
    setError(null);
    setMoved(false);
    preview.mutate({ id: collection.id, file }, { onError: (e) => setError(apiErrorMessage(e, "What the update would change could not be read.")) });
  };

  const start = (from: HTMLElement | null, file?: File) => {
    if (refusal) return;
    setProblem(null);
    preview.reset();
    update.reset();
    setOpen({ file, from });
    read(file);
  };

  const close = () => {
    setOpen(null);
    setError(null);
    setMoved(false);
  };

  const apply = () => {
    const found = preview.data;
    if (!open || !found || update.isPending) return;
    setError(null);
    setMoved(false);
    const file = open.file;
    update.mutate(
      { id: collection.id, source: file ? { file } : { ref: found.commit } },
      {
        onSuccess: (fresh) => {
          close();
          const at = fresh.sourceRef ? `Now at commit ${shortCommit(fresh.sourceRef)}.` : "Read again from its source.";
          useToast.getState().add({ type: "success", title: `${collection.name} updated`, message: file ? `Its files are now ${file.name}'s.` : at });
        },
        onError: (e) => {
          setMoved(apiErrorCode(e) === SOURCE_CHANGED);
          setError(apiErrorMessage(e, `${collection.name} was not updated.`));
        },
      },
    );
  };

  return {
    open,
    problem,
    fail: setProblem,
    start,
    readAgain: () => read(open?.file),
    apply,
    close,
    preview: preview.data ?? null,
    reading: preview.isPending,
    updating: update.isPending,
    error,
    moved,
  };
}

export type UpdateFlow = ReturnType<typeof useUpdateFlow>;
