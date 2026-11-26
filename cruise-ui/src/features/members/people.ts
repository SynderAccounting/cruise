import { ORG_ROLE_LABELS, rolesLabel } from "@/shared/roles";
import type { Member, OrgProject, OrgRole, UpdateMemberRequest } from "./api";

interface Named {
  firstName: string | null;
  lastName: string | null;
  email: string;
}

/** The name a person goes by on the page: first and last name, else their email. */
export function displayName(person: Named): string {
  return [person.firstName, person.lastName].filter(Boolean).join(" ") || person.email;
}

/** Up to two letters for the avatar: of the name, else of the email. */
export function initials(person: Named): string {
  const words = displayName(person).split(/[\s.@_-]+/).filter(Boolean);
  return words.slice(0, 2).map((word) => word.charAt(0).toUpperCase()).join("") || "?";
}

/** "Lead, Developer" — roles as the page names them, in a steady order; "no role" for none. */
export function rolesText(roles: string[]): string {
  return rolesLabel(roles) || "no role";
}

/**
 * The list's second line: "Backend · Developer" for one project, "2 projects" for more, "Every project" for a manager (the chip
 * beside it says why), and "· account disabled" when it is.
 */
export function reachLine(member: Member, projects: OrgProject[]): string {
  const held = member.projects;
  const reach =
    member.orgRole === "MANAGER"
      ? "Every project"
      : held.length === 1
        ? `${projects.find((p) => p.id === held[0].projectId)?.name ?? "1 project"} · ${rolesText(held[0].roles)}`
        : held.length === 0
          ? "No projects"
          : `${held.length} projects`;
  return member.enabled ? reach : `${reach} · account disabled`;
}

/** Whether [member] matches what was typed into "Find a person": their name or email, in any case. */
export function matches(member: Member, query: string): boolean {
  const wanted = query.trim().toLowerCase();
  return wanted === "" || displayName(member).toLowerCase().includes(wanted) || member.email.toLowerCase().includes(wanted);
}

/** One project's row in an access table: whether the person has access, and the roles they hold there. */
export interface ProjectRow {
  projectId: string;
  access: boolean;
  roles: string[];
}

/** The panel's editable copy of a person. */
export interface MemberDraft {
  firstName: string;
  lastName: string;
  orgRole: OrgRole;
  enabled: boolean;
  projects: ProjectRow[];
}

export function draftOf(member: Member, projects: OrgProject[]): MemberDraft {
  const held = new Map(member.projects.map((p) => [p.projectId, p.roles]));
  return {
    firstName: member.firstName ?? "",
    lastName: member.lastName ?? "",
    orgRole: member.orgRole,
    enabled: member.enabled,
    projects: projects.map((p) => ({ projectId: p.id, access: held.has(p.id), roles: held.get(p.id) ?? [] })),
  };
}

function sameRoles(a: string[], b: string[]): boolean {
  return a.length === b.length && a.every((role) => b.includes(role));
}

/** What [draft] changes in [saved], as one request — only what differs; null when nothing does. */
export function changesOf(saved: MemberDraft, draft: MemberDraft): UpdateMemberRequest | null {
  const request: UpdateMemberRequest = {};
  if (draft.firstName.trim() !== saved.firstName.trim()) request.firstName = draft.firstName.trim();
  if (draft.lastName.trim() !== saved.lastName.trim()) request.lastName = draft.lastName.trim();
  if (draft.orgRole !== saved.orgRole) request.orgRole = draft.orgRole;
  if (draft.enabled !== saved.enabled) request.enabled = draft.enabled;
  const before = new Map(saved.projects.map((row) => [row.projectId, row]));
  const projects = draft.projects
    .filter((row) => {
      const was = before.get(row.projectId);
      return !was || was.access !== row.access || (row.access && !sameRoles(was.roles, row.roles));
    })
    .map((row) => (row.access ? { projectId: row.projectId, access: true, roles: row.roles } : { projectId: row.projectId, access: false }));
  if (projects.length > 0) request.projects = projects;
  return Object.keys(request).length > 0 ? request : null;
}

/** What [draft] changes in [saved], a line each — "Organization role: Manager", "Backend: Developer, QA" — for the save bar. */
export function changeLines(saved: MemberDraft, draft: MemberDraft, projects: OrgProject[]): string[] {
  const lines: string[] = [];
  if (draft.firstName.trim() !== saved.firstName.trim() || draft.lastName.trim() !== saved.lastName.trim()) lines.push("Name");
  if (draft.orgRole !== saved.orgRole) lines.push(`Organization role: ${ORG_ROLE_LABELS[draft.orgRole]}`);
  if (draft.enabled !== saved.enabled) lines.push(draft.enabled ? "Account enabled" : "Account disabled");
  const before = new Map(saved.projects.map((row) => [row.projectId, row]));
  for (const row of draft.projects) {
    const was = before.get(row.projectId);
    if (was && was.access === row.access && (!row.access || sameRoles(was.roles, row.roles))) continue;
    const name = projects.find((p) => p.id === row.projectId)?.name ?? "A project";
    lines.push(row.access ? `${name}: ${rolesText(row.roles)}` : `${name}: no access`);
  }
  return lines;
}

/** Whether a Developer box is ticked where the person would hold it. */
export function holdsDeveloper(rows: ProjectRow[], manager: boolean): boolean {
  return rows.some((row) => (manager || row.access) && row.roles.includes("DEVELOPER"));
}
