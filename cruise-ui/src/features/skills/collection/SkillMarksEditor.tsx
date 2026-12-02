import { useState } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Tooltip } from "@/shared/ui/Tooltip";
import { useMarkSkill } from "../hooks";
import { MarkControls } from "../MarkControls";
import type { LibrarySkill, SkillMarks } from "../types";

/**
 * A skill's marks on its collection's card — the phases suggested for it and Runs tests — saved for that skill as each
 * changes: the controls show the change at once, and the saved marks once the library is read again. A refusal is shown
 * under them, as the server words it, and the marks go back to the saved ones. [refusal]: why this person may not change
 * them, said beside the controls, which are off.
 */
export function SkillMarksEditor({ collectionId, skill, refusal }: { collectionId: string; skill: LibrarySkill; refusal: string | null }) {
  const mark = useMarkSkill();
  // What the person set, while it is saved: a second change before the first is saved sends the marks as they then are.
  const [draft, setDraft] = useState<SkillMarks | null>(null);
  const [error, setError] = useState<string | null>(null);
  const saved: SkillMarks = { needsTests: skill.needsTests, suggestedPhases: skill.suggestedPhases };

  const change = (marks: SkillMarks) => {
    if (refusal) return;
    setError(null);
    setDraft(marks);
    mark.mutate(
      { collectionId, skillId: skill.id, marks },
      {
        onSuccess: () => setDraft(null),
        onError: (e) => {
          setDraft(null);
          setError(apiErrorMessage(e, `The marks of ${skill.name} were not saved.`));
        },
      },
    );
  };

  const controls = <MarkControls name={skill.name} value={draft ?? saved} disabled={refusal !== null} onChange={change} />;
  return (
    <>
      {refusal ? (
        <Tooltip content={refusal} side="bottom" className="w-full">
          <div>{controls}</div>
        </Tooltip>
      ) : (
        controls
      )}
      {error && (
        <p role="alert" className="mt-1 whitespace-pre-line text-[13px] text-red-700">
          {error}
        </p>
      )}
    </>
  );
}
