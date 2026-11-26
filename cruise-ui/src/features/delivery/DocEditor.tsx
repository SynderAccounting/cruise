import { Loader2 } from "lucide-react";
import { useToast } from "@/shared/hooks/useToast";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import type { PhaseDocument } from "./api";
import { useEditPhaseDocument } from "./hooks";

/** A text with every line ending as "\n" — what a textarea hands back, whatever it was given. */
const lf = (text: string) => text.replace(/\r\n?/g, "\n");

/**
 * The text of the document of the phase waiting for approval, to correct by hand. Saved against the text it was opened
 * with (`base`, `original`): a document somebody changed meanwhile is refused, and the draft stays for the person to keep.
 * A save is reported, and the editor closed, even when the person moved on before it finished.
 */
export function DocEditor({
  taskId,
  doc,
  base,
  original,
  draft,
  onDraft,
  onClose,
}: {
  taskId: string;
  doc: PhaseDocument;
  base: string;
  original: string;
  draft: string;
  onDraft: (text: string) => void;
  onClose: () => void;
}) {
  const edit = useEditPhaseDocument(taskId, {
    onSaved: (answer) => {
      const written = `Written to ${answer.writtenTo.join(", ")}.`;
      useToast.getState().add(
        answer.warnings.length > 0
          ? { type: "warning", title: `${doc.fileName} saved`, message: `${written} ${answer.warnings.join(" ")}` }
          : answer.writtenTo.length > 0
            ? { type: "success", title: `${doc.fileName} saved`, message: written }
            : { type: "info", title: "Nothing changed", message: `${doc.fileName} already says this.` },
      );
      onClose();
    },
    onFailed: (e) =>
      useToast.getState().add({ type: "error", title: "Not saved", message: apiErrorMessage(e, `Could not save ${doc.fileName}`) }),
  });
  // The textarea turns "\r\n" into "\n": a document written with "\r\n" is shown and compared without them, so opening it
  // changes nothing, and saved with them again, so its line endings stay as they were. Given "\r\n", React would set the
  // textarea's value again at every render, its text never matching, and move the cursor.
  const changed = lf(draft) !== lf(original);
  const content = original.includes("\r\n") ? draft.replace(/\r?\n/g, "\r\n") : draft;

  const save = () => edit.mutate({ phase: doc.phase, repo: doc.repo, content, base });

  return (
    <div className="flex-1 flex flex-col min-h-0">
      <textarea
        value={lf(draft)}
        onChange={(e) => onDraft(e.target.value)}
        spellCheck={false}
        aria-label={`Edit ${doc.fileName}`}
        className="flex-1 min-h-[320px] w-full resize-none p-4 font-mono text-sm leading-relaxed text-gray-800 focus:outline-none"
      />
      <div className="flex items-center gap-2 px-4 py-2 border-t border-gray-100 flex-shrink-0">
        <span className="mr-auto text-[11px] text-gray-500">Saved wherever the document lives: the branch, the working copy, the store.</span>
        <button
          type="button"
          onClick={onClose}
          disabled={edit.isPending}
          className="px-2.5 py-1 text-xs font-medium text-gray-700 rounded-md hover:bg-gray-100 disabled:opacity-50"
        >
          Cancel
        </button>
        <button
          type="button"
          onClick={save}
          disabled={!changed || edit.isPending}
          className="inline-flex items-center gap-1.5 px-3 py-1 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {edit.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />} Save
        </button>
      </div>
    </div>
  );
}
