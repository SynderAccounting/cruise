import { phaseLabel } from "@/features/delivery/phaseLabels";
import { shortCommit, sourceLinks } from "./library";
import { MarkControls } from "./MarkControls";
import { Pill, SkillState, Warning } from "./parts";
import type { SkillPreview } from "./sourceTypes";
import type { SkillMarks, SkillStatus } from "./types";

/** A skill as a source's holdings list it: one a preview found, or one just installed. */
export interface ListedSkill {
  key: string;
  name: string;
  description: string | null;
  hasScripts: boolean;
  needsTests: boolean;
  status: SkillStatus;
  error: string | null;
  suggestedPhases: readonly string[];
}

/** The marks of the skills listed, to set before they are installed, by the skill's name. */
export interface ListedMarks {
  of: (name: string) => SkillMarks;
  set: (name: string, marks: SkillMarks) => void;
  disabled: boolean;
}

/**
 * What a source holds — read, or just installed: where it comes from, what to know before a project uses it, and its skills.
 * Given [marks], each skill that installs has its marks' controls; else its marks are said.
 */
export function SourceHoldings({
  name,
  source,
  skills,
  marks,
}: {
  name: string;
  source: Pick<SkillPreview, "sourceType" | "sourceUrl" | "sourceRef" | "needsSetup">;
  skills: ListedSkill[];
  marks?: ListedMarks;
}) {
  const scripts = skills.filter((skill) => skill.status === "READY" && skill.hasScripts).length;
  const failed = skills.filter((skill) => skill.status === "FAILED").length;
  const links = sourceLinks(source);
  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap gap-x-4 gap-y-1 text-[13px] text-gray-600 [overflow-wrap:anywhere]">
        <span className="font-medium text-gray-900">{links ? links.label : (source.sourceUrl ?? "Uploaded archive")}</span>
        {source.sourceRef && <span>Commit {shortCommit(source.sourceRef)}</span>}
        <span>{skills.length === 1 ? "1 skill found" : `${skills.length} skills found`}</span>
        {failed > 0 && <span className="text-red-700">{failed === 1 ? "1 cannot be installed" : `${failed} cannot be installed`}</span>}
      </div>
      {source.needsSetup && <Warning>May need setup on the server: it has a setup script, which Cruise does not run.</Warning>}
      {scripts > 0 && (
        <Warning>
          {scripts === 1 ? "1 skill runs" : `${scripts} skills run`} a script of its own when a session uses {scripts === 1 ? "it" : "them"}, in the task's
          worktree.
        </Warning>
      )}
      {skills.length > 0 && (
        <ul aria-label={`Skills in ${name}`} className="divide-y divide-gray-100 rounded-xl border border-gray-200">
          {skills.map((skill) => (
            <li key={skill.key} className="flex flex-wrap items-start gap-x-3 gap-y-1 px-4 py-3">
              <div className="min-w-0 flex-[1_1_220px]">
                <div className="font-mono text-[13px] font-semibold text-gray-900 [overflow-wrap:anywhere]">{skill.name}</div>
                {skill.description && <p className="mt-0.5 text-[13px] leading-snug text-gray-600">{skill.description}</p>}
                {marks && skill.status === "READY" ? (
                  <MarkControls name={skill.name} value={marks.of(skill.name)} disabled={marks.disabled} onChange={(next) => marks.set(skill.name, next)} />
                ) : (
                  <SavedMarks skill={skill} />
                )}
              </div>
              {skill.hasScripts && <Pill tone="amber">runs a script</Pill>}
              {skill.status === "FAILED" && <SkillState ready={false} error={skill.error} />}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** A skill's marks as words: Runs tests, and the phases suggested for it. */
function SavedMarks({ skill }: { skill: ListedSkill }) {
  return (
    <>
      {skill.needsTests && <p className="mt-1 text-[13px] text-gray-500">Runs tests: a project whose sessions run none skips it.</p>}
      {skill.suggestedPhases.length > 0 && (
        <p className="mt-1 flex flex-wrap items-center gap-1.5 text-[13px] text-gray-500">
          Suggested for
          {skill.suggestedPhases.map((phase) => (
            <Pill key={phase} tone="blue">
              {phaseLabel(phase)}
            </Pill>
          ))}
        </p>
      )}
    </>
  );
}
