/**
 * The roles, in one place: what a person holds in a project, what a project's Lead may give, and how the pages name each one.
 * The server's `Roles` is the source; every list and label of the UI comes from here.
 */

/** The roles a person holds per project (the server's `Roles.PROJECT_ROLES`), in the order the pages show them. */
export const PROJECT_ROLES = ["PROJECT_MANAGER", "LEAD", "DEVELOPER", "QA", "PRODUCT_OWNER"] as const;

export type ProjectRole = (typeof PROJECT_ROLES)[number];

/**
 * The roles a project's Lead switches on and off on its People page (the server's `Roles.LEAD_ASSIGNABLE`), for anyone with
 * access, themselves included; Lead and Project Manager are a manager's call.
 */
export const LEAD_ASSIGNABLE_ROLES = ["DEVELOPER", "QA", "PRODUCT_OWNER"] as const;

export type LeadAssignableRole = (typeof LEAD_ASSIGNABLE_ROLES)[number];

/** A project role as the pages name it. */
export const ROLE_LABELS: Record<ProjectRole, string> = {
  PROJECT_MANAGER: "Project Manager",
  LEAD: "Lead",
  DEVELOPER: "Developer",
  QA: "QA",
  PRODUCT_OWNER: "Product Owner",
};

/**
 * A shared demo account (the server's `Roles.DEMO`), whose password is public: it sees what it reaches — a project's
 * settings too — and changes no setting and nothing of its own; its project roles act on tasks as they would.
 */
export const DEMO_ROLE = "DEMO";

/** Why a demo account cannot use a control — the server's refusal, word for word. */
export const DEMO_REFUSAL = "This is a demo account: it shows settings, its profile and its organization as they are, and changes none of them.";

/** What a demo account's read-only setting says beside its value. */
export const DEMO_READ_ONLY = "Read only for a demo account";

/** What a person is in their organization: a MANAGER runs it, a MEMBER works in the projects given to them. */
export const ORG_ROLE_LABELS = { MEMBER: "Member", MANAGER: "Manager" } as const;

/** Whether [role] is held per project rather than on the platform or in the organization. */
export function isProjectRole(role: string): role is ProjectRole {
  return (PROJECT_ROLES as readonly string[]).includes(role);
}

/** Whether [role] is one a project's Lead may give. */
export function isLeadAssignable(role: string): role is LeadAssignableRole {
  return (LEAD_ASSIGNABLE_ROLES as readonly string[]).includes(role);
}

/** Any role as the pages name it: a project role, an organization role, else the role as the server spells it. */
export function roleLabel(role: string): string {
  if (isProjectRole(role)) return ROLE_LABELS[role];
  if (role === "MEMBER" || role === "MANAGER") return ORG_ROLE_LABELS[role];
  return role;
}

/** "Developer, QA" — [roles] named, in the pages' order; the unknown ones last, as the server spells them. */
export function rolesLabel(roles: string[]): string {
  const known = PROJECT_ROLES.filter((role) => roles.includes(role)).map((role) => ROLE_LABELS[role]);
  const other = roles.filter((role) => !isProjectRole(role));
  return [...known, ...other].join(", ");
}
