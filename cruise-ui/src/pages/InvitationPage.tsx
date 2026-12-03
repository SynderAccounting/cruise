import { useEffect, useState, type ReactNode } from "react";
import { Link, useNavigate } from "react-router-dom";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Mail } from "lucide-react";
import { accountApi, takeLinkToken, tooManyAttempts } from "@/features/account/api";
import { AuthLayout, GoogleButton, Notice, ProviderButtons } from "@/features/account/AuthLayout";
import { useCountdown } from "@/features/account/countdown";
import { invitationClosed, type AcceptResponse } from "@/features/invitations/api";
import { useAcceptInvitation, useDeclineInvitation, usePreviewInvitation } from "@/features/invitations/hooks";
import { authApi } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { readMe } from "@/shared/api/me";
import { signOut } from "@/shared/accountChange";
import { useAuth } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { clearInvitationToken, peekInvitationToken, saveInvitationToken } from "@/shared/invitationLink";
import { roleLabel } from "@/shared/roles";
import { ACCOUNT_ROUTES } from "@/shared/routes";
import { SignupFields } from "./SignupPage";

function orgInitials(name: string): string {
  const words = name.split(/\s+/).filter(Boolean);
  return words.slice(0, 2).map((w) => w.charAt(0).toUpperCase()).join("") || "?";
}

/** Whole days until [iso]; 0 or negative once it has passed (shown as "less than a day"). */
function daysUntil(iso: string): number {
  return Math.ceil((new Date(iso).getTime() - Date.now()) / 86_400_000);
}

/** What a closed invitation's card says, by status (PENDING is handled separately). */
const CLOSED_MESSAGES: Record<string, (data: { organizationName: string; invitedBy: string | null }) => string> = {
  EXPIRED: (d) => `This invitation has expired. Ask ${d.invitedBy ?? "the person who invited you"} at ${d.organizationName} for a new one.`,
  ACCEPTED: () => "This invitation was already used.",
  REVOKED: () => "This invitation is no longer open.",
  DECLINED: () => "This invitation is no longer open.",
};

/**
 * Invitation at `/invite#token=…`: reads the token from the link's fragment once, keeps it in this tab for
 * 30 minutes, and shows the invitation by its status and who (if anyone) is signed in. Outside the app's shell, open to
 * anyone — not behind `ProtectedRoute` — since the whole point is to let a stranger sign up or sign in from here.
 */
export function InvitationPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const isAuthenticated = useAuth((s) => s.isAuthenticated());
  const user = useAuth((s) => s.user);

  const [token] = useState<string | null>(() => {
    const fromFragment = takeLinkToken(ACCOUNT_ROUTES.invite);
    if (fromFragment) {
      saveInvitationToken(fromFragment);
      return fromFragment;
    }
    return peekInvitationToken();
  });

  // A fresh read, so a person who signed in moments ago (Google, or the form) already has their confirmed address and
  // organization here — the store's restored copy from a previous session is not enough to decide Accept's state.
  useEffect(() => {
    if (isAuthenticated) void readMe();
  }, [isAuthenticated]);

  const preview = usePreviewInvitation(token);

  // An invalid token (404) or one that answers but is no longer PENDING: nothing here will ever need this token again,
  // so a sign-in in this tab should land where it normally would, not loop back to this same dead end.
  useEffect(() => {
    if (preview.isError && invitationClosed(preview.error)) clearInvitationToken();
  }, [preview.isError, preview.error]);
  useEffect(() => {
    if (preview.data && preview.data.status !== "PENDING") clearInvitationToken();
  }, [preview.data]);

  const accept = useAcceptInvitation();
  const decline = useDeclineInvitation();
  const [actionError, setActionError] = useState<string | null>(null);
  const [showSignup, setShowSignup] = useState(false);
  const [signupSentTo, setSignupSentTo] = useState<string | null>(null);
  const {
    data: options,
    isError: optionsError,
    refetch: refetchOptions,
  } = useQuery({ queryKey: ["auth-options"], queryFn: authApi.options, staleTime: 300_000, retry: false });

  if (token === null) {
    return (
      <InvitationShell>
        <p className="text-sm text-gray-600">This invitation link isn't valid.</p>
      </InvitationShell>
    );
  }

  if (preview.isLoading) {
    return (
      <InvitationShell>
        <p className="text-sm text-gray-500">Loading…</p>
      </InvitationShell>
    );
  }

  if (preview.isError || !preview.data) {
    return (
      <InvitationShell>
        <p className="text-sm text-gray-600">
          {tooManyAttempts(preview.error) ?? "This invitation link isn't valid — a newer email may have replaced it."}
        </p>
      </InvitationShell>
    );
  }

  const data = preview.data;

  if (data.status !== "PENDING") {
    const message = (CLOSED_MESSAGES[data.status] ?? (() => "This invitation link isn't valid."))(data);
    return (
      <InvitationShell>
        <p className="text-sm text-gray-600">{message}</p>
        {data.status === "ACCEPTED" && (
          <Link
            to="/"
            className="mt-5 inline-flex h-10 items-center justify-center rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500"
          >
            Open Cruise
          </Link>
        )}
      </InvitationShell>
    );
  }

  if (!data.orgActive) {
    return (
      <InvitationShell>
        <p className="text-sm text-gray-600">{data.organizationName} can't take new members right now.</p>
      </InvitationShell>
    );
  }

  // Past the two guards above (status is PENDING, the organization is active), the server always fills these.
  const email = data.email as string;
  const expiresIn = data.expiresAt ? daysUntil(data.expiresAt) : null;

  const afterAccept = async (result: AcceptResponse) => {
    clearInvitationToken();
    await readMe();
    queryClient.clear();
    if (result.skippedProjects.length > 0) {
      useToast.getState().add({
        type: "info",
        title: "Some access wasn't granted",
        message: result.skippedProjects.map((name) => `${name} was archived — ask a manager for access.`).join(" "),
      });
    }
    navigate(result.redirectTo, { replace: true });
  };

  const doAccept = () => {
    setActionError(null);
    accept.mutate(
      { token },
      {
        onSuccess: (result) => void afterAccept(result),
        onError: (err) => {
          if (invitationClosed(err)) {
            clearInvitationToken();
            void queryClient.invalidateQueries({ queryKey: ["invitation-preview", token] });
          }
          setActionError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not accept the invitation."));
        },
      },
    );
  };

  const doDecline = () => {
    setActionError(null);
    decline.mutate(
      { token },
      {
        onSuccess: () => {
          clearInvitationToken();
          void queryClient.invalidateQueries({ queryKey: ["invitation-preview", token] });
        },
        onError: (err) => {
          if (invitationClosed(err)) {
            clearInvitationToken();
            void queryClient.invalidateQueries({ queryKey: ["invitation-preview", token] });
          }
          setActionError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not decline the invitation."));
        },
      },
    );
  };

  // Signed out, the invitation opens afresh — kept for this tab — with the ways to sign in as its addressee.
  const switchAccount = () => signOut(ACCOUNT_ROUTES.invite);
  const matchesSignedIn = isAuthenticated && !!user && user.email.toLowerCase() === email.toLowerCase();

  return (
    <InvitationShell>
      <div className="mb-5 flex items-center gap-3">
        <span
          aria-hidden="true"
          className="grid h-11 w-11 shrink-0 place-items-center rounded-full bg-blue-100 text-[15px] font-semibold text-blue-700"
        >
          {orgInitials(data.organizationName)}
        </span>
        <h1 className="min-w-0 text-lg font-semibold text-gray-900">
          {data.invitedBy ?? "Someone"} invited you to {data.organizationName}
        </h1>
      </div>

      <p className="text-sm text-gray-600">
        Join the organization in Cruise{data.projects.length > 0 ? ` and start working on ${data.projects.length} of its projects.` : "."}
      </p>

      <span className="mt-4 inline-block rounded-full bg-gray-100 px-2.5 py-1 text-xs font-semibold text-gray-700">
        {data.orgRole === "MANAGER" ? "Manager" : "Member"}
      </span>

      {data.projects.length > 0 && (
        <div className="mt-4">
          <h2 className="text-sm font-semibold text-gray-900">Projects and roles</h2>
          <ul className="mt-2 space-y-1.5">
            {data.projects.map((p) => (
              <li key={p.key} className="flex items-center justify-between gap-3 rounded-lg border border-gray-200 px-3 py-2">
                <div className="min-w-0">
                  <p className="truncate text-sm font-medium text-gray-900">{p.name}</p>
                  <p className="font-mono text-xs text-gray-500">{p.key}</p>
                </div>
                <div className="flex shrink-0 gap-1">
                  {p.roles.map((r) => (
                    <span key={r} className="rounded-full bg-gray-100 px-2 py-0.5 text-xs text-gray-700">
                      {roleLabel(r)}
                    </span>
                  ))}
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}

      {actionError && (
        <div className="mt-4">
          <Notice tone="error">
            {actionError}
          </Notice>
        </div>
      )}

      <div className="mt-5">
        {showSignup ? (
          signupSentTo ? (
            <div className="rounded-lg border border-gray-200 bg-gray-50 p-4 text-center">
              <Mail className="mx-auto h-5 w-5 text-blue-700" aria-hidden="true" />
              <p className="mt-2 text-sm text-gray-700">
                We sent a link to <strong className="font-semibold text-gray-900">{signupSentTo}</strong>. Open it to choose your
                password — it is valid for 24 hours.
              </p>
            </div>
          ) : data.googleOnly ? (
            <GoogleButton />
          ) : options ? (
            <SignupFields options={options} fixedEmail={email} invitationToken={token} onSent={setSignupSentTo} />
          ) : optionsError ? (
            <p className="text-sm text-gray-600">
              Could not load the sign-up form —{" "}
              <button type="button" onClick={() => void refetchOptions()} className="font-medium text-blue-700 hover:text-blue-900">
                retry
              </button>
              .
            </p>
          ) : (
            <p className="text-sm text-gray-500">Loading…</p>
          )
        ) : !isAuthenticated ? (
          <div className="space-y-3">
            <p className="text-sm text-gray-700">
              This invitation is for <strong className="font-semibold text-gray-900">{email}</strong>.
            </p>
            {data.googleOnly ? <GoogleButton /> : <ProviderButtons providers={options?.providers} />}
            {!data.googleOnly && (
              <>
                <Link
                  to={`${ACCOUNT_ROUTES.signIn}?email=${encodeURIComponent(email)}`}
                  className="flex h-10 w-full items-center justify-center rounded-lg border border-gray-300 bg-surface text-sm font-medium text-gray-700 hover:bg-gray-50"
                >
                  Sign in
                </Link>
                <button
                  type="button"
                  onClick={() => setShowSignup(true)}
                  className="flex h-10 w-full items-center justify-center rounded-lg border border-gray-300 bg-surface text-sm font-medium text-gray-700 hover:bg-gray-50"
                >
                  Create an account
                </button>
              </>
            )}
          </div>
        ) : !user ? (
          <p className="text-sm text-gray-500">Loading…</p>
        ) : matchesSignedIn && user.emailVerified === false ? (
          <ConfirmEmailInline email={user.email} />
        ) : matchesSignedIn ? (
          <div className="space-y-3">
            <div className="flex flex-wrap gap-2">
              <button
                type="button"
                onClick={doDecline}
                disabled={decline.isPending || accept.isPending}
                className="h-10 rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
              >
                Decline
              </button>
              <button
                type="button"
                onClick={doAccept}
                disabled={accept.isPending || decline.isPending}
                className="h-10 rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
              >
                {accept.isPending ? "Accepting…" : "Accept invitation"}
              </button>
            </div>
            <p className="text-xs text-gray-500">
              Signed in as {user.email} ·{" "}
              <button type="button" onClick={switchAccount} className="font-medium text-blue-700 hover:text-blue-900">
                Not you? Switch account
              </button>
            </p>
          </div>
        ) : (
          <div className="space-y-3">
            <p className="text-sm text-gray-700">
              This invitation is for <strong className="font-semibold text-gray-900">{email}</strong>. You're signed in as{" "}
              {user.email}.
            </p>
            <button
              type="button"
              onClick={switchAccount}
              className="h-10 rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-700 hover:bg-gray-50"
            >
              Switch account
            </button>
          </div>
        )}
      </div>

      {expiresIn !== null && (
        <p className="mt-5 text-xs text-gray-500">
          Expires in {expiresIn <= 0 ? "less than a day" : `${expiresIn} day${expiresIn === 1 ? "" : "s"}`}
        </p>
      )}
    </InvitationShell>
  );
}

function InvitationShell({ children }: { children: ReactNode }) {
  return (
    <AuthLayout>
      <main className="w-full max-w-[440px] tablet:rounded-xl tablet:border tablet:border-gray-200 tablet:bg-surface tablet:p-8">{children}</main>
    </AuthLayout>
  );
}

/** Signed in as the invitation's own address, but it is not confirmed yet — `/welcome`'s VERIFY_EMAIL actions. */
function ConfirmEmailInline({ email }: { email: string }) {
  const [wait, startWait] = useCountdown();
  const [note, setNote] = useState<string | null>(null);

  const resend = async () => {
    setNote(null);
    try {
      await accountApi.resendConfirmation(email);
      setNote(`We sent a new link to ${email}.`);
      startWait(60);
    } catch (err) {
      setNote(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not send the email again."));
    }
  };

  return (
    <div className="space-y-2">
      <p className="text-sm text-gray-700">Confirm your email first — we sent a link to {email}.</p>
      <button
        type="button"
        onClick={() => void resend()}
        disabled={wait > 0}
        className="h-9 rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
      >
        {wait > 0 ? `Resend email (${wait} s)` : "Resend email"}
      </button>
      {note && <p className="text-sm text-gray-600">{note}</p>}
    </div>
  );
}
