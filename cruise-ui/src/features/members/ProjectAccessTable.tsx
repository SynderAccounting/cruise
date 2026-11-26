import { useQaAvailable } from "@/features/organization/hooks";
import { PROJECT_ROLES, ROLE_LABELS } from "@/shared/roles";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { projectPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import type { OrgProject } from "./api";
import type { ProjectRow } from "./people";

/**
 * One row per live project: an access switch and a box per project role, disabled while access is off. A manager
 * reaches every project, so their switch is locked on; their boxes stay editable — roles still decide who may, say, start
 * QA — and ticking one gives them the access row it is held on. Turning access off clears the row's roles. An organization
 * without QA has no QA box, and neither has a project QA is switched off for: a QA role somebody holds there
 * stays as it is, unused, and its box stays so that it can be taken away. Where it is narrower than 34rem (a phone, the
 * invite sheet) it is a card per project instead: the switch, then the roles as 44 px toggles.
 */
export function ProjectAccessTable({
  projects,
  rows,
  manager,
  onChange,
}: {
  projects: OrgProject[];
  rows: ProjectRow[];
  manager: boolean;
  onChange: (rows: ProjectRow[]) => void;
}) {
  const orgSlug = useOrgSlug();
  const qa = useQaAvailable();
  const roles = PROJECT_ROLES.filter((role) => qa || role !== "QA");
  // The QA role is offered where the project has QA — and shown where somebody holds it anyway, so it can be unticked.
  const offered = (project: OrgProject, role: string, row: ProjectRow) => role !== "QA" || project.qa !== false || row.roles.includes("QA");
  const change = (projectId: string, next: (row: ProjectRow) => ProjectRow) =>
    onChange(rows.map((row) => (row.projectId === projectId ? next(row) : row)));

  const rowOf = (project: OrgProject) => rows.find((r) => r.projectId === project.id) ?? { projectId: project.id, access: false, roles: [] };
  const toggleAccess = (project: OrgProject) => {
    if (!manager) change(project.id, (r) => (r.access ? { ...r, access: false, roles: [] } : { ...r, access: true }));
  };
  const toggleRole = (project: OrgProject, role: string, checked: boolean) =>
    change(project.id, (r) => ({
      ...r,
      access: true,
      roles: checked ? [...r.roles, role] : r.roles.filter((held) => held !== role),
    }));

  return (
    <div className="@container">
      {/* Narrow: a card per project. Drawn from the same rows as the table below; only one of the two is ever shown. */}
      <ul className="flex flex-col gap-2.5 @[34rem]:hidden" aria-label="Project access">
        {projects.map((project) => {
          const row = rowOf(project);
          const on = manager || row.access;
          return (
            <li key={project.id} className={cn("flex flex-col gap-3 rounded-xl border border-gray-200 px-4 py-3", on ? "bg-surface" : "bg-gray-50")}>
              <div className="flex items-center gap-3">
                <div className="min-w-0 flex-1">
                  <span className={cn("block font-medium", on ? "text-gray-900" : "text-gray-600")}>{project.name}</span>
                  <span className="block font-mono text-xs text-gray-500">
                    {manager ? "Managers reach every project" : on ? projectPath(orgSlug, project.key) : "No access"}
                  </span>
                </div>
                <AccessSwitch project={project} on={on} manager={manager} onToggle={() => toggleAccess(project)} />
              </div>
              <div className="flex flex-wrap gap-2" role="group" aria-label={`Roles in ${project.name}`}>
                {roles
                  .filter((role) => offered(project, role, row))
                  .map((role) => (
                  <label
                    key={role}
                    className={cn(
                      "inline-flex h-11 items-center gap-2 rounded-full border px-4 text-sm font-medium",
                      !on
                        ? "border-gray-200 text-gray-400"
                        : row.roles.includes(role)
                          ? "border-blue-600 bg-blue-50 text-blue-800"
                          : "border-gray-300 bg-surface text-gray-700",
                    )}
                  >
                    <input
                      type="checkbox"
                      checked={on && row.roles.includes(role)}
                      disabled={!on}
                      onChange={(e) => toggleRole(project, role, e.target.checked)}
                      className="h-4 w-4 accent-blue-600"
                    />
                    {ROLE_LABELS[role]}
                  </label>
                ))}
              </div>
            </li>
          );
        })}
      </ul>
      <div className="relative hidden overflow-x-auto rounded-lg border border-gray-200 @[34rem]:block">
        <table className="w-full min-w-[680px] border-collapse text-sm">
          <thead>
            <tr className="border-b border-gray-200 bg-gray-50">
              <th scope="col" className="px-4 py-2.5 text-left text-[13px] font-semibold text-gray-600">Project</th>
              <th scope="col" className="px-4 py-2.5 text-left text-[13px] font-semibold text-gray-600">Access</th>
              {roles.map((role) => (
                <th key={role} scope="col" className="w-[84px] px-2 py-2.5 text-center text-[13px] font-semibold text-gray-600">
                  {ROLE_LABELS[role]}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {projects.map((project) => {
              const row = rowOf(project);
              const on = manager || row.access;
              return (
                <tr key={project.id} className={cn("border-t border-gray-100 first:border-t-0", !on && "bg-gray-50")}>
                  <th scope="row" className="px-4 py-2.5 text-left font-normal">
                    <span className={cn("block font-medium", on ? "text-gray-900" : "text-gray-600")}>{project.name}</span>
                    <span className="block font-mono text-xs text-gray-500">{projectPath(orgSlug, project.key)}</span>
                  </th>
                  <td className="px-4 py-2.5">
                    <span className="inline-flex items-center gap-2">
                      <AccessSwitch project={project} on={on} manager={manager} onToggle={() => toggleAccess(project)} />
                      <span className={cn("text-[13px]", on ? "text-gray-900" : "text-gray-500")}>
                        {manager ? "On — managers reach every project" : on ? "On" : "No access"}
                      </span>
                    </span>
                  </td>
                  {roles.map((role) => (
                    <td key={role} className="px-2 py-2.5 text-center">
                      {offered(project, role, row) ? (
                        <input
                          type="checkbox"
                          aria-label={`${ROLE_LABELS[role]} in ${project.name}`}
                          checked={on && row.roles.includes(role)}
                          disabled={!on}
                          onChange={(e) => toggleRole(project, role, e.target.checked)}
                          className="h-4 w-4 accent-blue-600"
                        />
                      ) : (
                        <span className="text-gray-400" title={`QA is switched off for ${project.name}`}>
                          —
                        </span>
                      )}
                    </td>
                  ))}
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </div>
  );
}

/** Access to [project]: a switch, locked on for a manager, who reaches every project. [label] names it another way. */
export function AccessSwitch({
  project,
  on,
  manager,
  onToggle,
  label,
}: {
  project: OrgProject;
  on: boolean;
  manager: boolean;
  onToggle: () => void;
  label?: string;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={on}
      aria-disabled={manager}
      aria-label={label ?? `Access to ${project.name}`}
      onClick={onToggle}
      className={cn(
        "relative h-5 w-9 shrink-0 rounded-full transition-colors",
        on ? (manager ? "bg-blue-300" : "bg-blue-600") : "bg-gray-400",
        manager ? "cursor-not-allowed" : "cursor-pointer",
      )}
    >
      <span
        aria-hidden="true"
        className={cn("absolute top-0.5 h-4 w-4 rounded-full bg-white shadow-sm transition-[left]", on ? "left-[18px]" : "left-0.5")}
      />
    </button>
  );
}
