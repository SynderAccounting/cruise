import { useId, useState, type FormEvent } from "react";
import { apiErrorCode, apiErrorMessage } from "@/shared/api/errorMessage";
import { useInstallSkills, usePreviewSkills, type InstallSource, type SkillSource } from "../hooks";
import { ARCHIVE_NAME, MAX_COLLECTION_NAME, NOT_A_REPOSITORY, archiveProblem, collectionNameProblem, githubAddress, githubRepository } from "../library";
import { usePluginSource } from "./usePluginSource";
import { useSkillMarks } from "./useSkillMarks";
import type { SkillPreview } from "../sourceTypes";
import { ALL_PROJECTS, SOURCE_CHANGED, type CollectionAccess, type SkillCollection, type SkillSourceType } from "../types";

/** Where the dialog is: the source being chosen, what it holds being looked at, or the collection installed. */
export type InstallStage =
  | { step: "source" }
  | { step: "review"; preview: SkillPreview; source: SkillSource }
  | { step: "installed"; collection: SkillCollection };

/**
 * Install skill from step to step. Source: the kind of source, the repository's address, the .zip, or a marketplace's address
 * — Read lists its plugins — and the plugin chosen of it, and the collection's name — the repository's, "Your own" or the
 * plugin's, until it is typed; Read asks the server what the source holds. What it holds:
 * each skill's marks, the projects it is for, and Install, which installs what was read with those marks — refused when the
 * repository has moved on since, and then Read again reads it as it is now, the marks kept. A refusal is kept to be shown
 * in place, as the server words it, and the step stays for another try. [taken]: the names of the collections installed
 * already.
 */
export function useInstallFlow(taken: readonly string[]) {
  const preview = usePreviewSkills();
  const install = useInstallSkills();
  const marks = useSkillMarks();
  const plugin = usePluginSource();
  const ids = useId();
  const [kind, setKind] = useState<SkillSourceType>("GITHUB");
  const [url, setUrl] = useState("");
  const [file, setFile] = useState<File | null>(null);
  // Null until the name is typed: it follows the repository's or the plugin's name (or "Your own") until then.
  const [typedName, setTypedName] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  // The repository has a newer commit than the one its preview read: Read again shows it.
  const [moved, setMoved] = useState(false);
  const [stage, setStage] = useState<InstallStage>({ step: "source" });
  const [access, setAccess] = useState<CollectionAccess>(ALL_PROJECTS);

  const repository = githubRepository(url);
  // Unnamed, a collection is called as its source, cut to the longest name, as the server calls it.
  const sourceName = kind === "GITHUB" ? (repository?.name ?? "") : kind === "PLUGIN" ? (plugin.chosen ?? "") : ARCHIVE_NAME;
  const name = typedName ?? sourceName.slice(0, MAX_COLLECTION_NAME);
  const urlProblem = kind === "GITHUB" && url.trim() !== "" && !repository ? NOT_A_REPOSITORY : null;
  const fileProblem = kind === "ARCHIVE" && file ? archiveProblem(file) : null;
  const nameProblem = collectionNameProblem(name, taken);
  // The name says nothing until there is a source to name.
  const nameShown = typedName !== null || (kind === "GITHUB" ? repository !== null : kind === "PLUGIN" ? plugin.chosen !== null : file !== null);
  // The address as the server takes it, whatever was pasted after it: a slash, `.git`.
  const source: SkillSource | null =
    kind === "GITHUB"
      ? repository
        ? { kind, url: githubAddress(repository) }
        : null
      : kind === "PLUGIN"
        ? plugin.marketplace && plugin.chosen !== null
          ? { kind, url: plugin.marketplace.url, plugin: plugin.chosen }
          : null
        : file && !fileProblem
          ? { kind, file }
          : null;
  const reading = preview.isPending || plugin.reading;
  const busy = reading || install.isPending;
  // A plugin comes of a marketplace: Read reads the marketplace first, then the plugin chosen of it.
  const marketplaceFirst = kind === "PLUGIN" && !plugin.marketplace;
  const canRead = !busy && (marketplaceFirst ? plugin.address !== null : source !== null && nameProblem === null);
  // What was read, while it is looked at: how many of its skills install, and what keeps Install off, said under it — no
  // skill to install, no room for them, no project ticked.
  const reviewed = stage.step === "review" ? stage.preview : null;
  const ready = reviewed ? reviewed.skills.filter((skill) => skill.status === "READY").length : 0;
  const blocked = !reviewed
    ? null
    : ready === 0
      ? "None of its skills can be installed: the reasons are beside them."
      : (reviewed.roomProblem ?? (!access.allProjects && access.projectIds.length === 0 ? "Tick a project, or choose All projects." : null));

  /** Reads what [from] holds; [again]: the source read before, read again — its skills keep the marks they were given. */
  const read = (from: SkillSource, again = false) => {
    setError(null);
    setMoved(false);
    preview.mutate(from, {
      onSuccess: (found) => {
        marks.start(found.skills, again);
        setStage({ step: "review", preview: found, source: from });
      },
      onError: (e) => setError(apiErrorMessage(e, "The skills could not be read.")),
    });
  };

  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (!canRead) return;
    if (marketplaceFirst) plugin.readMarketplace();
    else if (source) read(source);
  };

  const runInstall = (found: SkillPreview, from: SkillSource) => {
    if (busy) return;
    setError(null);
    setMoved(false);
    const marked = marks.sent(found.skills);
    const named = { name: name.trim(), access, marks: marked };
    const what: InstallSource =
      from.kind === "ARCHIVE" ? { ...from, ...named } : { ...from, ...named, ref: found.sourceRef };
    install.mutate(what, {
      onSuccess: (collection) => setStage({ step: "installed", collection }),
      onError: (e) => {
        setMoved(apiErrorCode(e) === SOURCE_CHANGED);
        setError(apiErrorMessage(e, "The skills were not installed."));
      },
    });
  };

  const back = () => {
    setStage({ step: "source" });
    setError(null);
    setMoved(false);
  };

  // A change of the source or of its name answers another question: the last refusal goes.
  const chooseKind = (next: SkillSourceType) => {
    setKind(next);
    setError(null);
  };
  const changeUrl = (next: string) => {
    setUrl(next);
    setError(null);
  };
  const changeFile = (next: File | null) => {
    setFile(next);
    setError(null);
  };
  const changeName = (next: string) => {
    setTypedName(next);
    setError(null);
  };

  return {
    ids,
    stage,
    kind,
    url,
    file,
    name,
    urlProblem,
    fileProblem,
    nameProblem,
    nameShown,
    source,
    plugin,
    canRead,
    readLabel: reading ? "Reading…" : kind === "PLUGIN" && !marketplaceFirst ? "Read plugin" : "Read",
    access,
    marks,
    error,
    moved,
    reading,
    installing: install.isPending,
    busy,
    ready,
    blocked,
    read,
    submit,
    runInstall,
    back,
    chooseKind,
    changeUrl,
    changeFile,
    changeName,
    setAccess,
  };
}

export type InstallFlow = ReturnType<typeof useInstallFlow>;
