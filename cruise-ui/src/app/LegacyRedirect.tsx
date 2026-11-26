import { useEffect, useRef } from "react";
import { Link, Navigate, useLocation, useParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { projectsApi } from "@/features/projects/api";
import { homeMembership, lastProjectIn, membershipOfProject, projectsByKey } from "@/features/projects/projects";
import type { UserResponse } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { currentMembership, useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import {
  ACCOUNT_ROUTES,
  LEGACY_ROUTES,
  ORG_PAGES,
  chatPath,
  orgHomePath,
  orgPath,
  projectPath,
  taskPath,
  useProjectKey,
  type OrgPage,
  type ProjectSection,
} from "@/shared/routes";
import { PageSkeleton } from "@/shared/ui/Skeleton";
import { PageNotFound } from "./PageNotFound";
import { UserPending } from "./UserPending";

/**
 * The section's old address, from when Chat was called Brainstorm: the one place its old name is still
 * spelled. Each opens the page it always did — without a project, or in one — and the `?tab=` of a task's card.
 */
export const FORMER_CHAT_ADDRESS = {
  list: "/brainstorm",
  chat: "/brainstorm/:chatId",
  inProject: "brainstorm",
  inProjectChat: "brainstorm/:chatId",
  taskTab: "brainstorm",
} as const;

/**
 * An address that names no organization — the dashboard's, the task list's (its filters in the query string), the chats'
 * (Brainstorm's, as it was called) — opens the same page of the person's last project, in
 * its organization, its query string kept. `/` is where a sign-in lands: a person in no active organization goes on to
 * `/welcome` instead.
 */
export function ToLastProject({ section }: { section: ProjectSection }) {
  const user = useSettledUser();
  const { search, hash } = useLocation();
  if (!user) return <UserPending />;
  // In no organization, or in none that is active: `/welcome` says what they wait for.
  const home = homeMembership(user);
  if (!home) return <Navigate to={ACCOUNT_ROUTES.welcome} replace />;
  const last = lastProjectIn(home, user);
  // No project there: the organization's start page says what next — its checklist to a manager.
  if (!last) return <Navigate to={orgHomePath(home.slug)} replace />;
  return <Navigate to={projectPath(home.slug, last.key, section, search) + hash} replace />;
}

/**
 * A project's address in the old layout, `/p/{key}/…` — a bookmark, a Slack DM, the CLI's links: the same page in the
 * person's organization that has a project of that key. Keys are unique in one organization only, so where two of theirs
 * have one, the person picks; where none has, a note, and `/`.
 */
export function ToProjectByKey() {
  const { projectKey = "" } = useParams<{ projectKey: string }>();
  const { pathname, search, hash } = useLocation();
  const user = useSettledUser();
  const matches = user ? projectsByKey(user, projectKey) : [];
  const nowhere = user !== null && matches.length === 0;
  useNotFoundNote(nowhere, `${projectKey} is not a project you can open`);

  if (!user) return <UserPending />;
  // The rest of the address as it was typed — a section, a task, a chat — after the project.
  const rest = pathname.replace(/^\/p\/[^/]+/, "");
  const pathIn = (org: string, key: string) => projectPath(org, key) + rest + search + hash;
  if (matches.length === 1) return <Navigate to={pathIn(matches[0].membership.slug, matches[0].project.key)} replace />;
  if (matches.length > 1) {
    return (
      <Chooser
        heading={`${projectKey} is a project in ${countOf(matches.length)} of your organizations`}
        choices={matches.map(({ membership, project }) => ({
          id: project.id,
          label: `${membership.name} / ${project.name}`,
          detail: membership.slug,
          to: pathIn(membership.slug, project.key),
        }))}
      />
    );
  }
  return <Navigate to={LEGACY_ROUTES.home} replace />;
}

/**
 * An organization's page in the old layout, `/org/{page}` — a bookmark, the return from connecting a service (its query
 * string kept): the same page of the organization the tab has open, else of the one of the person's last project, else of
 * their oldest active one.
 */
export function ToOrgPage() {
  const params = useParams<{ page: string }>();
  const { search, hash } = useLocation();
  const user = useSettledUser();
  const scoped = useAuth(currentMembership);
  const named = (Object.keys(ORG_PAGES) as OrgPage[]).find((key) => ORG_PAGES[key] === params.page);
  if (!named) return <PageNotFound />;
  if (!user) return <UserPending />;
  const target = scoped ?? homeMembership(user);
  if (!target) return <Navigate to={ACCOUNT_ROUTES.welcome} replace />;
  return <Navigate to={orgPath(target.slug, named, search) + hash} replace />;
}

/**
 * A task's or a chat's address that names no project — a Slack DM, a bookmark, the CLI's "Open" line — opens the task or
 * the chat in the project of the person's that has it, in its organization: one match opens it there; none opens the last
 * project's list, with a note; several (one Jira key in two projects) let the person choose.
 */
export function ToProjectOf({ kind }: { kind: "task" | "chat" }) {
  const { issueKey = "", chatId = "" } = useParams();
  const { search } = useLocation();
  const user = useSettledUser();
  const id = kind === "task" ? issueKey : chatId;
  const located = useQuery({
    queryKey: ["projects", "locate", kind, id],
    queryFn: () => projectsApi.locate(kind === "task" ? { issueKey: id } : { chatId: id }),
    retry: false,
  });
  const what = kind === "task" ? id : "This chat";
  // Each match in its organization: the one the server names, else the person's that holds the project.
  const matches = (located.data ?? []).flatMap((match) => {
    const membership = membershipOfProject(user, match.id);
    const slug = match.organizationSlug ?? membership?.slug;
    return slug ? [{ ...match, slug, organization: match.organizationName ?? membership?.name ?? slug }] : [];
  });
  useNotFoundNote(located.data !== undefined && user !== null && matches.length === 0, `${what} is not in any project you can open`);

  if (located.error) {
    return (
      <div className="max-w-xl py-12">
        <p className="whitespace-pre-line text-sm text-gray-700">{apiErrorMessage(located.error, `Could not find the project of ${id}.`)}</p>
        <button type="button" onClick={() => located.refetch()} className="mt-3 text-sm font-medium text-blue-700 hover:text-blue-900">
          Try again
        </button>
      </div>
    );
  }
  if (!located.data) return <PageSkeleton />;
  if (!user) return <UserPending />;
  const pathIn = (org: string, projectKey: string) => (kind === "task" ? taskPath(org, projectKey, id, search) : chatPath(org, projectKey, id));
  if (matches.length === 1) return <Navigate to={pathIn(matches[0].slug, matches[0].key)} replace />;
  if (matches.length > 1) {
    // One organization: the projects' names say it all; several: each with its organization.
    const organizations = new Set(matches.map((match) => match.slug)).size;
    return (
      <Chooser
        heading={`${what} is in ${countOf(matches.length)} projects`}
        choices={matches.map((match) => ({
          id: match.id,
          label: organizations > 1 ? `${match.organization} / ${match.name}` : match.name,
          detail: match.key,
          to: pathIn(match.slug, match.key),
        }))}
      />
    );
  }
  const home = homeMembership(user);
  const last = lastProjectIn(home ?? undefined, user);
  if (!home || !last) return <NoProject />;
  return <Navigate to={projectPath(home.slug, last.key, kind === "task" ? "delivery" : "chat")} replace />;
}

/**
 * The person to decide by: as read in this tab — the stored copy may predate a project they were given — or, once a read
 * has failed, as this browser kept them; null until then, and when it kept nobody.
 */
function useSettledUser(): UserResponse | null {
  return useAuth((s) => (s.userFresh || s.userUnreachable ? s.user : null));
}

/** Once [nowhere] holds, a note that the address leads nowhere the person can go — said once. */
function useNotFoundNote(nowhere: boolean, message: string) {
  const told = useRef(false);
  useEffect(() => {
    if (!nowhere || told.current) return;
    told.current = true;
    useToast.getState().add({ type: "warning", title: "Not found", message });
  }, [nowhere, message]);
}

function countOf(n: number): string {
  return ["two", "three", "four"][n - 2] ?? String(n);
}

/** Two places an old address may mean — one Jira key in two projects, one project key in two organizations: the person picks. */
function Chooser({ heading, choices }: { heading: string; choices: { id: string; label: string; detail: string; to: string }[] }) {
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">{heading}</h2>
      <ul className="mt-4 flex flex-wrap gap-2">
        {choices.map((choice) => (
          <li key={choice.id}>
            <Link
              to={choice.to}
              replace
              className="inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3 text-sm font-medium text-gray-700 hover:bg-gray-50"
            >
              {choice.label}
              <span className="ml-2 font-mono text-xs text-gray-500">{choice.detail}</span>
            </Link>
          </li>
        ))}
      </ul>
    </div>
  );
}

/** A person who reaches no project: nothing to open until a manager gives them one. */
function NoProject() {
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">You have no project yet</h2>
      <p className="mt-2 text-sm text-gray-600">Ask a manager for access.</p>
    </div>
  );
}

/** A project's old Brainstorm address — opens the same page of Chat: the list, or the chat. */
export function ToChat() {
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  const { chatId } = useParams();
  return <Navigate to={chatId ? chatPath(orgSlug, projectKey, chatId) : projectPath(orgSlug, projectKey, "chat")} replace />;
}
