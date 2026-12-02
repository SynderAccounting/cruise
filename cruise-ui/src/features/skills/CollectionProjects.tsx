import { useId, useState } from "react";
import { Loader2 } from "lucide-react";
import { useOrgProjects } from "@/features/projects/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { cn } from "@/shared/ui/utils";
import type { CollectionAccess, SkillCollection } from "./types";
import { useShareSkillCollection } from "./hooks";
import { usesLost } from "./library";

const CANCEL = "rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200";
const PRIMARY =
  "inline-flex items-center justify-center gap-2 rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50";

/**
 * Which projects a collection is for: all of the organization's — a project made later too — or those ticked. A project it
 * is not for neither picks its skills nor sees its files.
 */
export function ProjectAccessPicker({ value, onChange, disabled }: { value: CollectionAccess; onChange: (value: CollectionAccess) => void; disabled?: boolean }) {
  const ids = useId();
  const projects = useOrgProjects();
  const live = (projects.data ?? []).filter((project) => project.archivedAt === null);
  const choose = (allProjects: boolean) => onChange({ allProjects, projectIds: allProjects ? [] : value.projectIds });
  const tick = (id: string, on: boolean) =>
    onChange({ allProjects: false, projectIds: on ? [...value.projectIds, id] : value.projectIds.filter((other) => other !== id) });
  return (
    <fieldset className="flex min-w-0 flex-col gap-2" disabled={disabled}>
      <legend className="mb-1 text-sm font-medium text-gray-700">Which projects may use these skills?</legend>
      {[
        { all: true, title: "All projects", help: "Every project of the organization, one made later too." },
        { all: false, title: "Chosen projects", help: "Only the projects ticked: the others neither pick these skills nor see their files." },
      ].map((option) => (
        <label
          key={String(option.all)}
          className={cn(
            "flex cursor-pointer items-start gap-3 rounded-xl border px-4 py-2.5",
            value.allProjects === option.all ? "border-accent bg-accent-soft" : "border-gray-200 hover:bg-gray-50",
          )}
        >
          <input type="radio" name={`${ids}-access`} checked={value.allProjects === option.all} onChange={() => choose(option.all)} className="mt-1" />
          <span className="min-w-0">
            <span className="block text-sm font-semibold text-gray-900">{option.title}</span>
            <span className="mt-0.5 block text-[13px] leading-snug text-gray-600">{option.help}</span>
          </span>
        </label>
      ))}
      {!value.allProjects &&
        (projects.isPending ? (
          <p className="text-[13px] text-gray-600">Reading the organization's projects…</p>
        ) : projects.error ? (
          <p role="alert" className="text-[13px] text-red-700">
            {apiErrorMessage(projects.error, "The organization's projects could not be read.")}
          </p>
        ) : (
          <ul aria-label="Projects" className="flex flex-col gap-1 rounded-xl border border-gray-200 px-4 py-2">
            {live.map((project) => (
              <li key={project.id}>
                <label className="flex min-h-11 cursor-pointer items-center gap-3 text-sm text-gray-900 tablet:min-h-9">
                  <input type="checkbox" checked={value.projectIds.includes(project.id)} onChange={(e) => tick(project.id, e.target.checked)} />
                  <span className="min-w-0 [overflow-wrap:anywhere]">{project.name}</span>
                </label>
              </li>
            ))}
            {live.length === 0 && <li className="py-2 text-[13px] text-gray-600">The organization has no project yet.</li>}
          </ul>
        ))}
    </fieldset>
  );
}

/**
 * Projects of a collection: the picker, and before Save what changing it takes away — the phases of each project it is no
 * longer for lose its skills — as Remove does. A refusal is shown in place, as the server words it.
 */
export function CollectionProjectsDialog({ collection, onClose }: { collection: SkillCollection; onClose: () => void }) {
  const share = useShareSkillCollection();
  const [access, setAccess] = useState<CollectionAccess>({ allProjects: collection.allProjects, projectIds: collection.projects.map((project) => project.id) });
  const [error, setError] = useState<string | null>(null);
  const lost = access.allProjects ? [] : usesLost(collection, access.projectIds);
  const save = () => {
    setError(null);
    share.mutate({ id: collection.id, access }, { onSuccess: onClose, onError: (e) => setError(apiErrorMessage(e, "The projects were not changed.")) });
  };
  return (
    <ResponsiveDialog
      title={`Projects of ${collection.name}`}
      width={560}
      onClose={onClose}
      footer={
        <DialogActions>
          <button type="button" onClick={onClose} className={CANCEL}>
            Cancel
          </button>
          <button type="button" onClick={save} disabled={share.isPending} className={PRIMARY}>
            {share.isPending && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
            {lost.length > 0 ? "Save, and take the skills away" : "Save"}
          </button>
        </DialogActions>
      }
    >
      <ProjectAccessPicker value={access} onChange={setAccess} disabled={share.isPending} />
      {lost.length > 0 && (
        <div role="status" className="rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
          <p className="font-medium">These phases lose its skills:</p>
          <ul className="mt-1 list-disc pl-5">
            {lost.map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
        </div>
      )}
      {error && (
        <p role="alert" className="whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {error}
        </p>
      )}
    </ResponsiveDialog>
  );
}
