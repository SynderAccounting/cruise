import { useState, type FormEvent } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import type { ProjectGithubToken, UserTokens } from "./api";
import { useSetProjectGithubToken } from "./hooks";
import { buttonClass, INPUT_CLASS, LABEL_CLASS, tokenRowId, type Tone, type TokenTest, type TokenTests } from "./profileParts";
import { Foot, ProfileCard, StateLine } from "./profileUi";
import { SaveForAllDialog } from "./SaveForAllDialog";

/** The projects of one organization, as the list holds them. */
interface OrgGroup {
  id: string;
  name: string;
  projects: ProjectGithubToken[];
}

function groupsOf(projects: ProjectGithubToken[]): OrgGroup[] {
  const groups: OrgGroup[] = [];
  for (const project of projects) {
    const id = project.organizationId || project.organizationSlug;
    const group = groups.find((g) => g.id === id);
    if (group) group.projects.push(project);
    else groups.push({ id, name: project.organizationName, projects: [project] });
  }
  return groups;
}

const count = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

/**
 * My profile → GitHub tokens: every project the person reaches, under its organization, with whether their token for it
 * is saved and — once tested here — whether it works. Test, Replace and Clear a saved one; Add token types one in, saved
 * and tested at once. Each organization's "Save one token for all" saves one token for the projects ticked in its dialog.
 * A token belongs to one project: none is the account's. The notice of the move from the account's token says, once, where
 * the old one went.
 */
export function GithubTokensCard({
  tokens,
  tests,
  editing,
  onEdit,
  onTest,
  onTested,
}: {
  tokens: UserTokens;
  tests: TokenTests;
  /** The project whose token form is open: one at a time. */
  editing: string | null;
  onEdit: (projectId: string | null) => void;
  onTest: (projectId: string) => void;
  /** A test result to keep, or none to forget the last one — a token replaced or cleared. */
  onTested: (projectId: string, test: TokenTest | undefined) => void;
}) {
  const [saveAll, setSaveAll] = useState<OrgGroup | null>(null);
  const groups = groupsOf(tokens.projects);

  return (
    <ProfileCard
      id="profile-tokens"
      title="GitHub tokens"
      sub="Pushes and pull requests of your tasks run under your token for that project. A token belongs to one project and never leaves the server."
    >
      {groups.length === 0 && (
        <p className="text-sm text-muted">You reach no project yet. Tokens are saved per project: once you have one, it is listed here.</p>
      )}
      {groups.map((group) => (
        <section key={group.id} aria-label={group.name} className="flex flex-col overflow-hidden rounded-[10px] border border-border">
          <div className="flex flex-col gap-2.5 border-b border-border bg-canvas px-3 py-3 tablet:flex-row tablet:flex-wrap tablet:items-center tablet:justify-between tablet:px-4">
            <span className="min-w-0">
              <b className="font-semibold text-fg">{group.name}</b>
              <small className="ml-2 text-[13px] text-faint">{count(group.projects.length, "project")}</small>
            </span>
            <button type="button" onClick={() => setSaveAll(group)} className={buttonClass("secondary", "w-full tablet:w-auto")}>
              {group.projects.length > 1 ? `Save one token for all ${group.projects.length}` : "Save a token"}
            </button>
          </div>
          <ul>
            {group.projects.map((project) => (
              <ProjectTokenRow
                key={project.projectId}
                project={project}
                test={tests[project.projectId]}
                editing={editing === project.projectId}
                onEdit={(open) => onEdit(open ? project.projectId : null)}
                onTest={() => onTest(project.projectId)}
                onTested={(test) => onTested(project.projectId, test)}
              />
            ))}
          </ul>
        </section>
      ))}
      <Foot>A project without your token runs your tasks under the portal's shared GitHub account; each session's log says which account it used.</Foot>
      {saveAll && (
        <SaveForAllDialog
          organizationName={saveAll.name}
          projects={saveAll.projects}
          tests={tests}
          onClose={() => setSaveAll(null)}
          onSaved={(projectIds) => {
            setSaveAll(null);
            if (editing && projectIds.includes(editing)) onEdit(null);
            projectIds.forEach(onTest);
          }}
        />
      )}
    </ProfileCard>
  );
}

/** What a project's row says of its token: saved, and how its last test here went; or none, and what that means. */
function stateOf(project: ProjectGithubToken, test: TokenTest | undefined): { tone: Tone; text: string } {
  if (test?.state === "testing") return { tone: "none", text: project.hasGithubToken ? "Saved · testing…" : "Testing…" };
  if (!project.hasGithubToken) return { tone: "none", text: "No token — your tasks here run under the shared account" };
  switch (test?.state) {
    case "works":
      return { tone: "ok", text: "Saved · works" };
    case "failed":
    case "none":
      return { tone: "warn", text: `Saved · ${test.reason}` };
    case "error":
      return { tone: "warn", text: `Saved · not tested: ${test.reason}` };
    default:
      return { tone: "ok", text: "Saved" };
  }
}

function ProjectTokenRow({
  project,
  test,
  editing,
  onEdit,
  onTest,
  onTested,
}: {
  project: ProjectGithubToken;
  test: TokenTest | undefined;
  editing: boolean;
  onEdit: (open: boolean) => void;
  onTest: () => void;
  onTested: (test: TokenTest | undefined) => void;
}) {
  const save = useSetProjectGithubToken();
  const [clearing, setClearing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const state = stateOf(project, test);
  const name = project.projectName;
  const testing = test?.state === "testing";

  const clear = () => {
    setError(null);
    save.mutate(
      { projectId: project.projectId, githubToken: "" },
      {
        onSuccess: () => {
          setClearing(false);
          onTested(undefined);
        },
        onError: (err) => setError(apiErrorMessage(err, `Could not clear your token for ${name}.`)),
      },
    );
  };

  return (
    <li id={tokenRowId(project.projectId)} className="flex scroll-mt-4 flex-wrap items-center gap-x-4 gap-y-3 border-t border-border-soft px-3 py-3.5 first:border-t-0 tablet:px-4">
      <div className="flex min-w-0 flex-[1_1_220px] flex-col gap-1">
        <span className="min-w-0 [overflow-wrap:anywhere]">
          <b className="font-semibold text-fg">{name}</b>
          <span className="ml-1.5 font-mono text-xs text-faint">{project.projectKey}</span>
        </span>
        <StateLine tone={state.tone}>
          <span role="status">{state.text}</span>
        </StateLine>
      </div>

      {!editing && !clearing && (
        <div className="flex w-full gap-2 tablet:w-auto tablet:flex-wrap [&>button]:flex-1 tablet:[&>button]:flex-none">
          {project.hasGithubToken ? (
            <>
              <button type="button" onClick={onTest} disabled={testing || save.isPending} className={buttonClass("secondary", "px-2 tablet:px-4")} aria-label={`Test your token for ${name}`}>
                {testing ? "Testing…" : "Test"}
              </button>
              <button
                type="button"
                onClick={() => {
                  setError(null);
                  onEdit(true);
                }}
                disabled={save.isPending}
                className={buttonClass("secondary", "px-2 tablet:px-4")}
                aria-label={`Replace your token for ${name}`}
              >
                Replace
              </button>
              <button type="button" onClick={() => setClearing(true)} disabled={save.isPending} className={buttonClass("danger", "px-2 tablet:px-4")} aria-label={`Clear your token for ${name}`}>
                Clear
              </button>
            </>
          ) : (
            <button
              type="button"
              onClick={() => {
                setError(null);
                onEdit(true);
              }}
              className={buttonClass("primary")}
              aria-label={`Add a token for ${name}`}
            >
              Add token
            </button>
          )}
        </div>
      )}

      {clearing && (
        <div className="flex basis-full flex-wrap items-center gap-2 rounded-[10px] bg-canvas p-3">
          <p className="min-w-0 flex-[1_1_220px] text-sm text-fg">Clear your token for {name}? Your tasks there then run under the shared account.</p>
          <div className="flex w-full gap-2 tablet:w-auto [&>button]:flex-1 tablet:[&>button]:flex-none">
            <button type="button" onClick={() => setClearing(false)} disabled={save.isPending} className={buttonClass("ghost")}>
              Cancel
            </button>
            <button type="button" onClick={clear} disabled={save.isPending} className={buttonClass("solidDanger")}>
              {save.isPending ? "Clearing…" : "Clear"}
            </button>
          </div>
        </div>
      )}

      {editing && (
        <TokenForm
          project={project}
          onCancel={() => onEdit(false)}
          onSaved={() => {
            onEdit(false);
            onTest();
          }}
        />
      )}

      {error && (
        <p role="alert" className="basis-full whitespace-pre-line text-[13px] text-danger">
          {error}
        </p>
      )}
    </li>
  );
}

/**
 * A project's token typed in: Save and test saves it, closes, and tests it — the row then says how that went. Mounted only
 * while open, so a form opened again starts empty.
 */
function TokenForm({ project, onCancel, onSaved }: { project: ProjectGithubToken; onCancel: () => void; onSaved: () => void }) {
  const save = useSetProjectGithubToken();
  const [token, setToken] = useState("");
  const [error, setError] = useState<string | null>(null);
  const name = project.projectName;

  const submit = (event: FormEvent) => {
    event.preventDefault();
    const typed = token.trim();
    if (!typed) return;
    setError(null);
    save.mutate(
      { projectId: project.projectId, githubToken: typed },
      {
        onSuccess: onSaved,
        onError: (err) => setError(apiErrorMessage(err, `Could not save the token for ${name}.`)),
      },
    );
  };

  return (
    <form onSubmit={submit} className="flex basis-full flex-wrap items-end gap-2 rounded-[10px] bg-canvas p-3">
      <div className="flex min-w-0 flex-[1_1_260px] flex-col gap-1.5">
        <label htmlFor={`token-${project.projectId}`} className={LABEL_CLASS}>
          {project.hasGithubToken ? `New token for ${name}` : `Token for ${name}`}
        </label>
        <input
          id={`token-${project.projectId}`}
          type="password"
          autoFocus
          autoComplete="new-password"
          spellCheck={false}
          value={token}
          onChange={(e) => setToken(e.target.value)}
          placeholder="ghp_…"
          className={INPUT_CLASS}
        />
      </div>
      <div className="flex w-full gap-2 tablet:w-auto [&>button]:flex-1 tablet:[&>button]:flex-none">
        <button type="button" onClick={onCancel} disabled={save.isPending} className={buttonClass("ghost")}>
          Cancel
        </button>
        <button type="submit" disabled={save.isPending || !token.trim()} className={buttonClass("primary")}>
          {save.isPending ? "Saving…" : "Save and test"}
        </button>
      </div>
      <p className="basis-full text-xs text-faint">
        A personal access token (classic) that reads and writes {name}'s repositories — the guide lists the scopes it needs.
      </p>
      {error && (
        <p role="alert" className="basis-full whitespace-pre-line text-[13px] text-danger">
          {error}
        </p>
      )}
    </form>
  );
}
