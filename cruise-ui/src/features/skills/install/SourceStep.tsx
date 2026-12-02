import { cn } from "@/shared/ui/utils";
import { MAX_ARCHIVE_MB, MAX_COLLECTION_NAME } from "../library";
import type { SkillSourceType } from "../types";
import { PluginFields } from "./PluginFields";
import { ArchiveField, GitHubAddressField } from "./SourceFields";
import type { InstallFlow } from "./useInstallFlow";

const SOURCES: { kind: SkillSourceType; title: string; help: string }[] = [
  {
    kind: "GITHUB",
    title: "A GitHub repository",
    help: "Every SKILL.md of a public repository, at the commit Cruise reads. gstack and superpowers install this way.",
  },
  {
    kind: "ARCHIVE",
    title: "A .zip archive",
    help: `One or more folders, each with a SKILL.md and its files: your team's own skills. Up to ${MAX_ARCHIVE_MB} MB.`,
  },
  {
    kind: "PLUGIN",
    title: "A Claude Code plugin",
    help: "The skills of a plugin from a Claude Code marketplace on GitHub; its commands, agents, hooks and MCP servers are not installed.",
  },
];

/** What the name follows until it is typed, by the kind of source. */
const NAME_HELP: Record<SkillSourceType, string> = {
  GITHUB: "The repository's name unless you type another.",
  ARCHIVE: "How the library names your skills.",
  PLUGIN: "The plugin's name unless you type another.",
};

/** What Read is reading, by the kind of source. */
const READING: Record<SkillSourceType, string> = { GITHUB: "repository", ARCHIVE: "archive", PLUGIN: "plugin" };

/**
 * Install skill's first step, a form the dialog's Read sends: where the skills come from — the repository's address, the
 * .zip, or a marketplace's address and the plugin chosen of it — and the collection's name, the repository's, "Your own" or
 * the plugin's until it is typed.
 */
export function SourceStep({ flow }: { flow: InstallFlow }) {
  const { ids, kind, busy, nameShown, nameProblem } = flow;
  return (
    <form id={`${ids}-form`} onSubmit={flow.submit} className="flex flex-col gap-4">
      <fieldset className="flex min-w-0 flex-col gap-2" disabled={busy}>
        <legend className="mb-2 text-sm font-medium text-gray-700">Where do the skills come from?</legend>
        {SOURCES.map((option) => (
          <label
            key={option.kind}
            className={cn(
              "flex cursor-pointer items-start gap-3 rounded-xl border px-4 py-3",
              kind === option.kind ? "border-accent bg-accent-soft" : "border-gray-200 hover:bg-gray-50",
            )}
          >
            <input type="radio" name={`${ids}-source`} checked={kind === option.kind} onChange={() => flow.chooseKind(option.kind)} className="mt-1" />
            <span className="min-w-0">
              <span className="block text-sm font-semibold text-gray-900">{option.title}</span>
              <span className="mt-0.5 block text-[13px] leading-snug text-gray-600">{option.help}</span>
            </span>
          </label>
        ))}
      </fieldset>

      {kind === "GITHUB" ? (
        <GitHubAddressField url={flow.url} problem={flow.urlProblem} helpId={`${ids}-url-help`} disabled={busy} onChange={flow.changeUrl} />
      ) : kind === "PLUGIN" ? (
        <PluginFields plugin={flow.plugin} ids={ids} disabled={busy} />
      ) : (
        <ArchiveField file={flow.file} problem={flow.fileProblem} helpId={`${ids}-file-help`} disabled={busy} onChange={flow.changeFile} />
      )}

      {/* A plugin's collection is named once there is a plugin to name: its name until another is typed. */}
      {(kind !== "PLUGIN" || flow.plugin.chosen !== null) && (
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-gray-700">Collection name</span>
          <input
            type="text"
            required
            maxLength={MAX_COLLECTION_NAME}
            autoComplete="off"
            disabled={busy}
            value={flow.name}
            aria-invalid={nameShown && nameProblem !== null}
            aria-describedby={`${ids}-name-help`}
            onChange={(e) => flow.changeName(e.target.value)}
            className="input h-11 tablet:h-10"
          />
          <span id={`${ids}-name-help`} className={cn("mt-1 block text-xs", nameShown && nameProblem ? "text-red-700" : "text-gray-600")}>
            {(nameShown && nameProblem) || NAME_HELP[kind]}
          </span>
        </label>
      )}

      {flow.reading && !flow.plugin.reading && (
        <p role="status" className="text-[13px] text-gray-600">
          Cruise is reading the {READING[kind]}: a large one takes a minute. Nothing is installed yet.
        </p>
      )}
      {flow.error && (
        <p role="alert" className="whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {flow.error}
        </p>
      )}
    </form>
  );
}
