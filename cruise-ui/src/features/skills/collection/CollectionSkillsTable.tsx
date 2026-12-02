import { usesByPhase } from "../library";
import { Pill, SkillState } from "../parts";
import type { LibrarySkill } from "../types";
import { SkillMarksEditor } from "./SkillMarksEditor";

/**
 * Collection [name]'s [skills] in a table: each with its description and its marks — the phases suggested for it and Runs
 * tests, each skill's saved as they change — the project phases that use it, and whether it is installed, or why not. It
 * scrolls sideways in its box where the page is narrow. [refusal]: why this person may not change the marks.
 */
export function CollectionSkillsTable({
  collectionId,
  name,
  skills,
  refusal,
}: {
  collectionId: string;
  name: string;
  skills: LibrarySkill[];
  refusal: string | null;
}) {
  return (
    <div className="overflow-x-auto">
      {/* Fixed columns: every collection's table lines up with the others. */}
      <table className="w-full min-w-[640px] table-fixed border-collapse text-sm">
        <caption className="sr-only">Skills in {name}</caption>
        <colgroup>
          <col />
          <col className="w-[30%]" />
          <col className="w-[22%]" />
        </colgroup>
        <thead>
          <tr className="text-left text-[13px] text-gray-600">
            <th scope="col" className="py-2.5 pl-4 pr-3 font-medium tablet:pl-5">
              Skill
            </th>
            <th scope="col" className="px-3 py-2.5 font-medium">
              Phases using it
            </th>
            <th scope="col" className="py-2.5 pl-3 pr-4 font-medium tablet:pr-5">
              Status
            </th>
          </tr>
        </thead>
        <tbody>
          {skills.map((skill) => (
            <SkillRow key={skill.id} collectionId={collectionId} skill={skill} refusal={refusal} />
          ))}
        </tbody>
      </table>
    </div>
  );
}

function SkillRow({ collectionId, skill, refusal }: { collectionId: string; skill: LibrarySkill; refusal: string | null }) {
  const phases = usesByPhase(skill.phases);
  return (
    <tr className="border-t border-gray-100 align-top">
      <td className="py-3 pl-4 pr-3 tablet:pl-5">
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-mono text-[13px] font-semibold text-gray-900 [overflow-wrap:anywhere]">{skill.name}</span>
          {skill.hasScripts && <Pill tone="amber">runs a script</Pill>}
        </div>
        {skill.description && <p className="mt-0.5 leading-snug text-gray-600">{skill.description}</p>}
        <SkillMarksEditor collectionId={collectionId} skill={skill} refusal={refusal} />
      </td>
      <td className="px-3 py-3">
        {phases.length === 0 ? (
          <span className="text-[13px] text-gray-500">No project uses it yet</span>
        ) : (
          <ul className="flex flex-col gap-1.5">
            {phases.map((use) => (
              <li key={use.phase} className="flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
                <Pill tone="blue">{use.label}</Pill>
                <span className="text-[13px] text-gray-600">
                  {use.projects.map((project) => (project.required ? `${project.name} (required)` : project.name)).join(", ")}
                </span>
              </li>
            ))}
          </ul>
        )}
      </td>
      <td className="py-3 pl-3 pr-4 tablet:pr-5">
        <SkillState ready={skill.status === "READY"} error={skill.error} />
      </td>
    </tr>
  );
}
