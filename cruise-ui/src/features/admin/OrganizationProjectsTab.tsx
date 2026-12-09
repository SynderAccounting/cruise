import type { AdminOrgProject } from "./api";
import { formatDate } from "./format";
import { cn } from "@/shared/ui/utils";

/** AdminOrg's Projects tab: live ones first, then the archived ones, each with Delete…; cards on a phone, a table from 40rem. */
export function OrganizationProjectsTab({ projects, onDelete }: { projects: AdminOrgProject[]; onDelete: (project: AdminOrgProject) => void }) {
  const sorted = [...projects].sort((a, b) => Number(!!a.archivedAt) - Number(!!b.archivedAt));
  if (sorted.length === 0) {
    return <p className="rounded-xl border border-dashed border-gray-300 bg-surface p-6 text-center text-sm text-gray-600">No projects here.</p>;
  }
  return (
    <>
      {/* Cards, below 40rem. */}
      <ul className="flex flex-col gap-2.5 @[40rem]:hidden">
        {sorted.map((project) => (
          <li key={project.id} className="flex flex-col gap-2 rounded-xl border border-gray-200 bg-surface p-4">
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0">
                <p className="font-semibold text-gray-900 [overflow-wrap:anywhere]">{project.name}</p>
                <p className="text-xs text-gray-500">{project.key}</p>
              </div>
              <ProjectStatus project={project} />
            </div>
            <p className="text-xs text-gray-500 [overflow-wrap:anywhere]">
              Created {formatDate(project.createdAt)}
              {project.createdBy && ` by ${project.createdBy}`}
              {project.archivedAt && ` · archived ${formatDate(project.archivedAt)}${project.archivedBy ? ` by ${project.archivedBy}` : ""}`}
            </p>
            {project.archivedAt && (
              <DeleteProjectButton project={project} onDelete={onDelete} className="h-11 w-full justify-center" />
            )}
          </li>
        ))}
      </ul>
      <div className="hidden rounded-xl border border-gray-200 bg-surface @[40rem]:block">
        <table className="w-full table-fixed border-collapse text-sm">
          <thead>
            <tr className="bg-gray-50 text-left text-[13px] font-medium text-gray-600">
              <th scope="col" className="py-3 pl-5 pr-3 font-medium">Project</th>
              <th scope="col" className="w-[6.5rem] p-3 font-medium">Status</th>
              <th scope="col" className="w-[24%] p-3 font-medium">Created</th>
              <th scope="col" className="w-[24%] p-3 font-medium">Archived</th>
              <th scope="col" className="w-[7rem] py-3 pl-3 pr-5 text-right font-medium">
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {sorted.map((project) => (
              <tr key={project.id} className="border-t border-gray-100 align-top">
                <td className="py-3 pl-5 pr-3">
                  <p className="font-semibold text-gray-900 [overflow-wrap:anywhere]">{project.name}</p>
                  <p className="text-xs text-gray-500">{project.key}</p>
                </td>
                <td className="p-3">
                  <ProjectStatus project={project} />
                </td>
                <td className="p-3 text-gray-600">
                  {formatDate(project.createdAt)}
                  {project.createdBy && <span className="block text-xs text-gray-400 [overflow-wrap:anywhere]">{project.createdBy}</span>}
                </td>
                <td className="p-3 text-gray-600">
                  {project.archivedAt ? (
                    <>
                      {formatDate(project.archivedAt)}
                      {project.archivedBy && <span className="block text-xs text-gray-400 [overflow-wrap:anywhere]">{project.archivedBy}</span>}
                    </>
                  ) : (
                    "—"
                  )}
                </td>
                <td className="whitespace-nowrap py-2.5 pl-3 pr-5 text-right">
                  {project.archivedAt && <DeleteProjectButton project={project} onDelete={onDelete} className="h-8" />}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}

function ProjectStatus({ project }: { project: AdminOrgProject }) {
  return (
    <span
      className={cn(
        "inline-flex shrink-0 rounded-full px-2 py-0.5 text-xs font-semibold",
        project.archivedAt ? "bg-gray-100 text-gray-600" : "bg-emerald-50 text-emerald-700",
      )}
    >
      {project.archivedAt ? "Archived" : "Live"}
    </span>
  );
}

/** Delete… on an archived project. */
function DeleteProjectButton({ project, onDelete, className }: { project: AdminOrgProject; onDelete: (project: AdminOrgProject) => void; className?: string }) {
  return (
    <button
      type="button"
      onClick={() => onDelete(project)}
      className={cn(
        "inline-flex items-center rounded-lg border border-red-300 bg-surface px-2.5 text-[13px] font-medium text-red-700 hover:bg-red-50",
        className,
      )}
    >
      Delete…
    </button>
  );
}
