import { Link } from "react-router-dom";
import { useAuth } from "@/shared/hooks/useAuth";
import { PROJECT_ROLES, roleLabel } from "@/shared/roles";
import { projectPath } from "@/shared/routes";
import { membershipsOf } from "@/features/projects/projects";
import type { MyProfile, RoleProject } from "./api";
import type { TokenTest } from "./profileParts";
import { Foot, ProfileCard, StateLine } from "./profileUi";

const GIVEN_BY = "Roles are given by the project's Lead or Project Manager";

/**
 * My profile → My roles in {project}: the roles the person holds in the project they have open, read-only — nobody picks
 * one for themselves; they are given on the project's People page, linked from here for whoever may open it — and whether
 * the token a Developer's work there runs under is saved. Outside any project there is no role to show.
 */
export function RoleCard({
  profile,
  hasToken,
  test,
  onAddToken,
}: {
  profile: MyProfile;
  /** Whether the person's GitHub token for [MyProfile.roleProject] is saved, as the freshest of the page's reads says. */
  hasToken: boolean;
  test: TokenTest | undefined;
  /** Opens the project's Add token in GitHub tokens. */
  onAddToken: (projectId: string) => void;
}) {
  const project = profile.roleProject;
  const user = useAuth((s) => s.user);
  if (!project) {
    const none = membershipsOf(user).length === 0;
    return (
      <ProfileCard id="profile-role" title="My roles">
        <p className="text-sm text-muted">
          {none
            ? "Roles are held in an organization's projects — you belong to no organization yet."
            : "Roles are held in an organization's projects — you have no project yet. A manager of your organization gives you one."}
        </p>
      </ProfileCard>
    );
  }
  const held = PROJECT_ROLES.filter((role) => profile.roles.includes(role));
  const manager = profile.roles.includes("MANAGER");
  // The People page is open to the project's Leads and Project Managers, and to the organization's managers.
  const slug = membershipsOf(user).find((membership) => membership.id === project.organizationId)?.slug;
  const people = slug && (manager || held.includes("LEAD") || held.includes("PROJECT_MANAGER")) ? projectPath(slug, project.key, "people") : null;

  return (
    <ProfileCard id="profile-role" title={`My roles in ${project.name}`} sub={`${project.organizationName} · the project you have open`}>
      {held.length > 0 || manager ? (
        <ul aria-label={`Your roles in ${project.name}`} className="flex flex-wrap gap-2">
          {manager && <RoleChip>{`Manager · runs ${project.organizationName}`}</RoleChip>}
          {held.map((role) => (
            <RoleChip key={role}>{roleLabel(role)}</RoleChip>
          ))}
        </ul>
      ) : (
        <p className="text-sm text-muted">You hold no role in {project.name} yet: you see everything in it and change nothing.</p>
      )}
      <TokenHint project={project} hasToken={hasToken} test={test} onAddToken={() => onAddToken(project.id)} />
      <Foot>
        {people ? (
          <Link to={people} className="font-medium text-link hover:underline">
            {GIVEN_BY}
          </Link>
        ) : (
          GIVEN_BY
        )}
      </Foot>
    </ProfileCard>
  );
}

function RoleChip({ children }: { children: string }) {
  return <li className="inline-flex h-[26px] items-center rounded-full bg-sunken px-2.5 text-xs font-medium text-fg">{children}</li>;
}

/** Whether the token a Developer's work in the project runs under is there — and, once tested on this page, whether it works. */
function TokenHint({ project, hasToken, test, onAddToken }: { project: RoleProject; hasToken: boolean; test: TokenTest | undefined; onAddToken: () => void }) {
  const lead = `A Developer's work in ${project.name} runs under your ${project.name} token`;
  if (!hasToken) {
    return (
      <div className="flex flex-col items-start gap-2">
        <StateLine tone="warn">{`${lead}: none is saved yet.`}</StateLine>
        <button type="button" onClick={onAddToken} className="ml-4 inline-flex min-h-11 items-center text-sm font-medium text-link hover:underline desktop:min-h-0">
          Add a token for {project.name}
        </button>
      </div>
    );
  }
  if (test?.state === "works") return <StateLine tone="ok">{`${lead}: saved and working.`}</StateLine>;
  if (test?.state === "failed" || test?.state === "none") {
    return <StateLine tone="warn">{`${lead}: saved, but its last test failed — see GitHub tokens.`}</StateLine>;
  }
  return <StateLine tone="ok">{`${lead}: saved.`}</StateLine>;
}
