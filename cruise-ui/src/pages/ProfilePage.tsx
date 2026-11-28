import { useCallback, useEffect, useState, type ReactNode } from "react";
import { useLocation, useNavigate } from "react-router-dom";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth, useCurrentMembership } from "@/shared/hooks/useAuth";
import { useDocumentTitle } from "@/shared/hooks/useDocumentTitle";
import { PROFILE_ROUTE } from "@/shared/routes";
import { DEMO_REFUSAL, DEMO_ROLE } from "@/shared/roles";
import { Skeleton } from "@/shared/ui/Skeleton";
import { GithubTokensCard } from "@/features/users/GithubTokensCard";
import { useMyProfile, useMyTokens } from "@/features/users/hooks";
import { OrganizationsCard } from "@/features/users/OrganizationsCard";
import { ProfileDetailsCard } from "@/features/users/ProfileDetailsCard";
import { testProjectToken, tokenRowId, type ProfileLocationState, type TokenTest, type TokenTests } from "@/features/users/profileParts";
import { RoleCard } from "@/features/users/RoleCard";
import { SignInMethodsSection } from "@/features/users/SignInMethods";

/**
 * My profile (`/profile`, outside any organization's pages): the person's name; their roles in the project they have open;
 * their GitHub tokens, one per project, by organization; the ways they sign in; and their organizations. Opened from the
 * email at the foot of the sidebar. Two columns on a wide screen — the name and the tokens, then the role, sign-in and
 * organizations — and one on a phone, the role right after the name. A token's tests are kept here, not on the server: the
 * role's hint and the token's row both say the last one. A demo account sees it all and changes nothing: no name, token,
 * way to sign in or organization it leaves — every control off, and the page says why.
 */
export function ProfilePage() {
  useDocumentTitle("My profile · Cruise");
  const profile = useMyProfile();
  const tokens = useMyTokens();
  const emailVerified = useAuth((s) => s.user?.emailVerified === true);
  const demo = useAuth((s) => s.hasRole(DEMO_ROLE));
  const tabOrgId = useCurrentMembership()?.id ?? null;
  const location = useLocation();
  const navigate = useNavigate();
  const [linkResult] = useState(() => (location.state as ProfileLocationState | null)?.linkResult);
  const [tests, setTests] = useState<TokenTests>({});
  const [editing, setEditing] = useState<string | null>(null);

  // The link's outcome shows once: a reload of the page does not bring it back.
  useEffect(() => {
    if ((location.state as ProfileLocationState | null)?.linkResult) navigate(PROFILE_ROUTE, { replace: true, state: null });
  }, [location.state, navigate]);

  const setTest = useCallback((projectId: string, test: TokenTest | undefined) => setTests((current) => ({ ...current, [projectId]: test })), []);
  const runTest = useCallback(
    (projectId: string) => {
      setTest(projectId, { state: "testing" });
      void testProjectToken(projectId).then((test) => setTest(projectId, test));
    },
    [setTest],
  );

  // The role's "Add a token": that project's form opens, in sight.
  const addTokenFor = (projectId: string) => {
    setEditing(projectId);
    requestAnimationFrame(() => document.getElementById(tokenRowId(projectId))?.scrollIntoView({ block: "center", behavior: "smooth" }));
  };

  const error = profile.error ?? tokens.error;
  if (error && (!profile.data || !tokens.data)) {
    return (
      <Frame>
        <div role="alert" className="rounded-xl border border-border bg-surface p-5 text-sm text-fg">
          <p className="whitespace-pre-line">{apiErrorMessage(error, "Could not load your profile.")}</p>
          <button
            type="button"
            onClick={() => {
              void profile.refetch();
              void tokens.refetch();
            }}
            className="mt-3 inline-flex min-h-11 items-center font-medium text-link hover:underline desktop:min-h-0"
          >
            Try again
          </button>
        </div>
      </Frame>
    );
  }
  if (!profile.data || !tokens.data) {
    return (
      <Frame>
        <div aria-busy="true" className="flex flex-wrap gap-6">
          <Skeleton className="h-64 min-w-0 flex-[999_1_420px] rounded-xl" />
          <Skeleton className="h-64 min-w-0 flex-[1_1_280px] rounded-xl" />
        </div>
      </Frame>
    );
  }

  const me = profile.data;
  const roleProject = me.roleProject;
  // The token list is read after every save; the profile's own flag may lag behind it by a read.
  const roleHasToken = roleProject
    ? (tokens.data.projects.find((project) => project.projectId === roleProject.id)?.hasGithubToken ?? roleProject.hasGithubToken)
    : false;

  return (
    <Frame>
      {demo && (
        <p role="status" className="rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
          {DEMO_REFUSAL}
        </p>
      )}
      {/* A demo account's controls are all off at once: the fieldset disables every one inside it. */}
      <fieldset disabled={demo} className="m-0 min-w-0 border-0 p-0">
      {/* One column on a phone, the role right after the name; two from a tablet on. The columns' boxes step aside on a
          phone (`contents`), so each card keeps its place in the page and what is typed in it survives a resize. */}
      <div className="flex flex-col gap-4 tablet:flex-row tablet:flex-wrap tablet:items-start tablet:gap-5 desktop:gap-6">
        <div className="contents tablet:flex tablet:min-w-0 tablet:flex-[999_1_420px] tablet:flex-col desktop:flex-[999_1_460px] tablet:gap-5 desktop:gap-6">
          <div className="order-1 min-w-0 tablet:order-none">
            <ProfileDetailsCard profile={me} emailVerified={emailVerified} />
          </div>
          <div className="order-3 min-w-0 tablet:order-none">
            <GithubTokensCard tokens={tokens.data} tests={tests} editing={editing} onEdit={setEditing} onTest={runTest} onTested={setTest} />
          </div>
        </div>
        <div className="contents tablet:flex tablet:min-w-0 tablet:flex-[1_1_280px] tablet:flex-col desktop:flex-[1_1_320px] tablet:gap-5 desktop:gap-6">
          <div className="order-2 min-w-0 tablet:order-none">
            <RoleCard profile={me} hasToken={roleHasToken} test={roleProject ? tests[roleProject.id] : undefined} onAddToken={addTokenFor} />
          </div>
          <div className="order-4 min-w-0 tablet:order-none">
            <SignInMethodsSection linkResult={linkResult} />
          </div>
          <div className="order-5 min-w-0 tablet:order-none">
            <OrganizationsCard openNowId={tabOrgId ?? roleProject?.organizationId ?? null} />
          </div>
        </div>
      </div>
      </fieldset>
    </Frame>
  );
}

function Frame({ children }: { children: ReactNode }) {
  return (
    <div className="mx-auto flex w-full max-w-[1120px] flex-col gap-5 desktop:gap-6">
      <header>
        <h1 className="text-[22px] font-semibold tracking-tight text-fg desktop:text-2xl">My profile</h1>
        <p className="mt-1 hidden max-w-[62ch] text-sm text-muted tablet:block">
          Your name, your roles in the project you have open, the GitHub tokens your work runs under, and the ways you sign in.
        </p>
      </header>
      {children}
    </div>
  );
}
