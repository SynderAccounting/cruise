import { useRef, type ChangeEvent } from "react";
import { Loader2, RefreshCw, Upload } from "lucide-react";
import { archiveProblem, newerCommit, shortCommit } from "../library";
import type { SkillCollection } from "../types";
import { CardAction } from "./CardAction";
import type { UpdateFlow } from "./useUpdateFlow";

const ICON = "h-3.5 w-3.5";

/**
 * Update on a GitHub or plugin collection's card — "Update to commit abc1234" once Check for updates found a newer one: it
 * reads what the update would change, and shows it before anything changes.
 */
export function UpdateFromSource({ collection, refusal, update }: { collection: SkillCollection; refusal: string | null; update: UpdateFlow }) {
  const newer = newerCommit(collection);
  const text = newer ? `Update to commit ${shortCommit(newer)}` : "Update";
  const busy = update.open !== null && update.reading;
  return (
    <CardAction
      label={newer ? `${text} for ${collection.name}` : `Update ${collection.name}`}
      refusal={refusal}
      busy={busy}
      attention={newer !== null}
      onClick={(button) => update.start(button)}
    >
      {busy ? <Loader2 className={`${ICON} animate-spin`} aria-hidden="true" /> : <RefreshCw className={ICON} aria-hidden="true" />}
      {text}
    </CardAction>
  );
}

/** Upload a new .zip on an archive's card: once the file chosen is one, it reads what the update would change, and shows it. */
export function UploadNewArchive({ collection, refusal, update }: { collection: SkillCollection; refusal: string | null; update: UpdateFlow }) {
  const archive = useRef<HTMLInputElement>(null);
  const button = useRef<HTMLButtonElement | null>(null);
  const chosen = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    // Emptied, so choosing the same file again after a fix is a change too.
    event.target.value = "";
    if (!file) return;
    const problem = archiveProblem(file);
    if (problem) update.fail(problem);
    else update.start(button.current, file);
  };
  return (
    <>
      <CardAction
        label={`Upload a new .zip for ${collection.name}`}
        refusal={refusal}
        onClick={(clicked) => {
          button.current = clicked;
          archive.current?.click();
        }}
      >
        <Upload className={ICON} aria-hidden="true" />
        Upload a new .zip
      </CardAction>
      <input ref={archive} type="file" accept=".zip,application/zip" tabIndex={-1} aria-hidden="true" onChange={chosen} className="hidden" />
    </>
  );
}
