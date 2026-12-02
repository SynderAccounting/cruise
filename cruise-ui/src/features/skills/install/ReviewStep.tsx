import { cn } from "@/shared/ui/utils";
import { ProjectAccessPicker } from "../CollectionProjects";
import type { SkillSource } from "../hooks";
import { leftOutWords, sizeText } from "../library";
import { SourceHoldings } from "../SourceHoldings";
import type { SkillPreview } from "../sourceTypes";
import type { InstallFlow } from "./useInstallFlow";

/** What Install reads again, by the kind of source. */
const SOURCE_WORD = { GITHUB: "repository", ARCHIVE: "archive", PLUGIN: "plugin" } as const;

/**
 * Install skill's second step: what the source holds, read and not installed yet — for a plugin, which one, and what of it
 * is not installed — its skills, each with what it runs, its marks to set — the phases suggested for it, Runs tests — and
 * why one cannot be installed — the room it takes, the projects it is for, and what keeps Install off.
 */
export function ReviewStep({ flow, preview: found, source: from }: { flow: InstallFlow; preview: SkillPreview; source: SkillSource }) {
  const { ids, ready, blocked } = flow;
  const name = flow.name.trim();
  const leftOut = found.leftOut ? leftOutWords(found.leftOut) : [];
  return (
    <>
      <p className="text-sm text-gray-700">
        Nothing is installed yet. Install adds {ready === 1 ? "this skill" : "these skills"} to the library as <strong>{name}</strong>, taking{" "}
        {sizeText(found.sizeBytes)}.
      </p>
      {from.kind === "PLUGIN" && (
        <div className="rounded-lg border border-gray-200 bg-surface-2 px-4 py-3 text-sm text-gray-700 [overflow-wrap:anywhere]">
          <p>
            The skills of the plugin <strong className="font-mono text-[13px]">{from.plugin}</strong>, and nothing else of it.
          </p>
          {leftOut.length > 0 && <p className="mt-1">Not installed from this plugin: {leftOut.join(", ")}.</p>}
        </div>
      )}
      <p className="text-[13px] leading-relaxed text-gray-600">
        Mark each skill as the organization means it: the phases it suits, where a project's Use suggested phases offers it, and Runs tests — a project
        whose sessions run no tests skips it. You can change them later on its card.
      </p>
      <SourceHoldings
        name={name}
        source={found}
        skills={found.skills.map((skill) => ({ ...skill, key: `${skill.path}/${skill.name}` }))}
        marks={{ of: flow.marks.of, set: flow.marks.set, disabled: flow.busy }}
      />
      <ProjectAccessPicker value={flow.access} onChange={flow.setAccess} disabled={flow.busy} />
      {blocked && (
        <p id={`${ids}-blocked`} className={cn("text-[13px]", found.roomProblem && ready > 0 ? "font-medium text-red-700" : "text-gray-600")}>
          {blocked}
        </p>
      )}
      {flow.installing && (
        <p role="status" className="text-[13px] text-gray-600">
          Cruise is reading the {SOURCE_WORD[from.kind]} again to install it.
        </p>
      )}
      {flow.error && (
        <p role="alert" className="whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {flow.error}
        </p>
      )}
    </>
  );
}
