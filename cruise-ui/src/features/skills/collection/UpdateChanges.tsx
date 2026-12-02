import { phaseLabel } from "@/features/delivery/phaseLabels";
import { shortCommit, sizeText } from "../library";
import { Warning } from "../parts";
import type { UpdatePreview } from "../sourceTypes";
import type { SkillCollection } from "../types";

/** What an update reads: the new .zip's name, or the commit read against the one installed. */
function sourceLine(collection: SkillCollection, preview: UpdatePreview, file?: File): string {
  if (file) return `The skills of ${file.name}, in place of ${collection.sourceUrl ?? "the archive uploaded"}.`;
  const installed = collection.sourceRef ? shortCommit(collection.sourceRef) : null;
  const read = preview.commit ? shortCommit(preview.commit) : null;
  if (!read) return "Its source as it is now.";
  if (read === installed) return `Its source is still at commit ${read}, the one installed.`;
  return installed ? `Commit ${read}, in place of commit ${installed}.` : `Commit ${read}.`;
}

/**
 * What an update would make of [collection], read and not applied yet: the source read, the skills it adds, removes and
 * keeps, those it cannot install and why, the project phases that lose a removed skill, and the room its files would take —
 * and why they would not fit ([blockedId] names that line, for Update to point at).
 */
export function UpdateChanges({ collection, preview, file, blockedId }: { collection: SkillCollection; preview: UpdatePreview; file?: File; blockedId: string }) {
  const failed = preview.skills.filter((skill) => skill.status === "FAILED");
  const scripts = preview.skills.filter((skill) => skill.status === "READY" && skill.hasScripts && preview.added.includes(skill.name)).length;
  const groups = [
    { title: "Added", names: preview.added },
    { title: "Removed", names: preview.removed },
    { title: "Kept", names: preview.kept },
  ];
  return (
    <div className="flex flex-col gap-4 text-sm text-gray-700">
      <p className="[overflow-wrap:anywhere]">Nothing changes until you update. {sourceLine(collection, preview, file)}</p>
      <dl className="grid grid-cols-1 gap-x-4 gap-y-1 rounded-xl border border-gray-200 px-4 py-3 tablet:grid-cols-[max-content_1fr] tablet:gap-y-2">
        {groups.map((group) => (
          <div key={group.title} className="contents">
            <dt className="font-medium text-gray-900">
              {group.title} <span className="font-normal text-gray-500">{group.names.length}</span>
            </dt>
            <dd className="mb-2 font-mono text-[13px] text-gray-700 [overflow-wrap:anywhere] tablet:mb-0">
              {group.names.length === 0 ? <span className="font-sans text-gray-500">none</span> : group.names.join(", ")}
            </dd>
          </div>
        ))}
      </dl>
      {failed.length > 0 && (
        <Warning tone="red">
          {failed.length === 1 ? "1 skill cannot be installed" : `${failed.length} skills cannot be installed`}:{" "}
          {failed.map((skill) => `${skill.name} (${skill.error ?? "no reason given"})`).join("; ")}
        </Warning>
      )}
      {scripts > 0 && <Warning>{scripts === 1 ? "1 added skill runs" : `${scripts} added skills run`} a script of its own when a session uses it, in the task's worktree.</Warning>}
      {preview.losing.length > 0 && (
        <div role="note" className="rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-amber-900">
          <p className="font-medium">These phases lose a removed skill:</p>
          <ul className="mt-1 list-disc pl-5">
            {preview.losing.map((lost) => (
              <li key={`${lost.project}/${lost.phase}/${lost.skill}`}>
                {lost.project}: {phaseLabel(lost.phase)} loses <span className="font-mono text-[13px]">{lost.skill}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
      <p>
        Its files would take {sizeText(preview.sizeBytes)}
        {collection.sizeBytes > 0 && `, ${sizeText(collection.sizeBytes)} now`}.
      </p>
      {preview.roomProblem && (
        <p id={blockedId} className="font-medium text-red-700">
          {preview.roomProblem}
        </p>
      )}
    </div>
  );
}
