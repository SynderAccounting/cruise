import { useParams } from "react-router-dom";

/**
 * Where the portal's pages live. Every page is under its organization: a project's under `/o/{org}/p/{key}`, the
 * organization's own under `/o/{org}/members` and its siblings. An organization is named by its slug and a project by its
 * key, and neither ever changes, so a link stays good. The addresses of before — `/p/{key}/…`, `/org/{page}` and the
 * older ones — stay, and open the same page in the right organization (`LegacyRedirect`). Signing in and the account's
 * pages are outside the app's shell ([ACCOUNT_ROUTES], `/organizations/new` among them). The platform
 * admin's pages ([ADMIN_ROUTES]) are their own shell. `/invite` opens an invitation link. My profile
 * ([PROFILE_ROUTE]) is in the app's shell, under no organization.
 *
 * Every link to a page is built here: nothing else spells a page's path.
 */

/** The route of an organization's pages: `:orgSlug` is its slug, in any case (replaced by the slug as it is spelled). */
export const ORG_ROUTE = "/o/:orgSlug";

/** The route of a project's pages: `:projectKey` is the project's key (its id is taken too, and replaced by the key). */
export const PROJECT_ROUTE = "/o/:orgSlug/p/:projectKey";

/** The organization's own pages, outside any project: their paths under [ORG_ROUTE]. */
export const ORG_PAGES = {
  members: "members",
  projects: "projects",
  settings: "settings",
  /** The checklist: a manager's way to its first task. */
  getStarted: "get-started",
} as const;

export type OrgPage = keyof typeof ORG_PAGES;

/** A section of a project's pages, as its path names it; "" is the project's dashboard. */
export type ProjectSection = "" | "delivery" | "chat" | "audit" | "settings" | "people";

const SECTIONS: readonly string[] = ["delivery", "chat", "audit", "settings", "people"];

/** The old addresses — bookmarks, Slack DMs, the CLI's links — each opening its page in the right project. */
export const LEGACY_ROUTES = {
  home: "/",
  delivery: "/delivery",
  task: "/delivery/:issueKey",
  /** A project's pages in the old layout, when a person belonged to one organization: its key alone. */
  project: "/p/:projectKey/*",
  /** The organization's pages in the old layout. */
  org: "/org/:page",
} as const;

/** Signing in and the pages of an account, outside the app's shell. */
export const ACCOUNT_ROUTES = {
  signIn: "/login",
  signUp: "/signup",
  verifyEmail: "/verify-email",
  forgotPassword: "/forgot-password",
  resetPassword: "/reset-password",
  /** The mailed link that finishes a sign-in whose service does not vouch for the address (Atlassian's), `#token=…`. */
  confirmSignIn: "/sign-in/confirm",
  /** A signed-in person in no organization: what they wait for. */
  welcome: "/welcome",
  /** The organization wizard: a verified person in no organization, sign-up mode OPEN. */
  newOrganization: "/organizations/new",
  /** Invitation: an invitation link, `#token=…` in the fragment — outside the shell, not behind ProtectedRoute. */
  invite: "/invite",
  /** A new installation's first administrator, made with the setup code from the portal's log while it holds no account. */
  setup: "/setup",
} as const;

/**
 * My profile: the person's own account — name, role, GitHub tokens per project, sign-in methods, organizations. Inside the
 * app's shell, but under no organization: it is the person's, whichever organization a tab has open.
 */
export const PROFILE_ROUTE = "/profile";

/**
 * The sign-in page on the way back from "Forgot password?" during a CLI sign-in: `?cli=1` is the one
 * address that resumes the CLI sign-in still pending in the tab; any other visit to the sign-in page drops it.
 */
export const CLI_RESUME_PARAM = "cli";

export function signInResumingCli(): string {
  return `${ACCOUNT_ROUTES.signIn}?${CLI_RESUME_PARAM}=1`;
}

/** The platform admin's pages: their own shell, `ADMIN` only; `/admin` redirects to
 *  [organizations]. */
export const ADMIN_ROUTES = {
  home: "/admin",
  organizations: "/admin/organizations",
  organization: (id: string) => `/admin/organizations/${id}`,
  people: "/admin/people",
  settings: "/admin/settings",
  audit: "/admin/audit",
} as const;

/** [search] as a path's query string: "?a=1" for "a=1" or "?a=1", nothing for nothing. */
function query(search?: string): string {
  const text = (search ?? "").replace(/^\?/, "");
  return text ? `?${text}` : "";
}

/** The address of organization [org] (its slug): its start page, the project the person opened last in it. */
export function orgHomePath(org: string): string {
  return `/o/${encodeURIComponent(org)}`;
}

/** The path of [section] of project [projectKey] in organization [org], with [search] as its query string. */
export function projectPath(org: string, projectKey: string, section: ProjectSection = "", search?: string): string {
  const base = `${orgHomePath(org)}/p/${encodeURIComponent(projectKey)}`;
  return (section ? `${base}/${section}` : base) + query(search);
}

/** The path of task [issueKey]'s card in project [projectKey] of organization [org], with [search] — the list's filters, a tab — kept. */
export function taskPath(org: string, projectKey: string, issueKey: string, search?: string): string {
  return `${projectPath(org, projectKey, "delivery")}/${encodeURIComponent(issueKey)}${query(search)}`;
}

/** The path of chat [chatId] in project [projectKey] of organization [org]. */
export function chatPath(org: string, projectKey: string, chatId: string): string {
  return `${projectPath(org, projectKey, "chat")}/${encodeURIComponent(chatId)}`;
}

/** The path of organization [org]'s page [page], with [search] — a section, say — as its query string. */
export function orgPath(org: string, page: OrgPage, search?: string): string {
  return `${orgHomePath(org)}/${ORG_PAGES[page]}${query(search)}`;
}

/** The section of Organization settings that holds the organization's library of skills. */
export const SKILLS_LIBRARY_SECTION = "skills";

/** The address of organization [org]'s library of skills: its section of Organization settings. */
export function skillsLibraryPath(org: string): string {
  return orgPath(org, "settings", `section=${SKILLS_LIBRARY_SECTION}`);
}

/** [pathname] with organization [org] where its `/o/{…}` names it in another case. */
export function withOrgSlug(pathname: string, org: string): string {
  return pathname.replace(/^\/o\/[^/]+/, orgHomePath(org));
}

/** A task's address that names no project ([LEGACY_ROUTES.task]): it opens the task in whichever project has it. */
export function anyProjectTaskPath(issueKey: string): string {
  return `/delivery/${encodeURIComponent(issueKey)}`;
}

/**
 * [pathname] with project [projectKey] of organization [org] where its `/o/{…}/p/{…}` names the project another way: by
 * its id, or its key in another case.
 */
export function withProjectKey(pathname: string, org: string, projectKey: string): string {
  return pathname.replace(/^\/o\/[^/]+\/p\/[^/]+/, projectPath(org, projectKey));
}

/**
 * The page of project [projectKey] of organization [org] that matches [pathname]: the same section, without what names a
 * thing of the other project's — a task's card opens the list, a chat the list of chats. From an organization's page,
 * the project's dashboard.
 */
export function switchedPath(pathname: string, org: string, projectKey: string): string {
  const section = /^\/o\/[^/]+\/p\/[^/]+\/([^/?#]+)/.exec(pathname)?.[1] ?? "";
  return projectPath(org, projectKey, SECTIONS.includes(section) ? (section as ProjectSection) : "");
}

/** The key of the project whose pages these are — under the project's route only, where `ProjectScope` resolved it. */
export function useProjectKey(): string {
  return useParams<{ projectKey: string }>().projectKey ?? "";
}
