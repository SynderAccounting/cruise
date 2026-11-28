import { useEffect, useRef, useState, type ReactNode, type MutableRefObject } from "react";
import { Link, Navigate, useNavigate } from "react-router-dom";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Copy, LogOut, Mail } from "lucide-react";
import { accountApi, tooManyAttempts } from "@/features/account/api";
import { useCountdown } from "@/features/account/countdown";
import { invitationClosed, type AcceptResponse } from "@/features/invitations/api";
import { NOT_ACTIVE_HINT, notActiveTitle } from "@/features/organization/status";
import { useAcceptInvitation, useDeclineInvitation } from "@/features/invitations/hooks";
import { authApi, type UserResponse } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { readMe, stopReadingMe } from "@/shared/api/me";
import { useAuth } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { clearInvitationToken } from "@/shared/invitationLink";
import { ORG_ROLE_LABELS, rolesLabel } from "@/shared/roles";
import { ACCOUNT_ROUTES, ADMIN_ROUTES } from "@/shared/routes";
import { CruiseLogo } from "@/shared/ui/CruiseLogo";
import { PageSkeleton } from "@/shared/ui/Skeleton";

/** How often the page reads the person again while they wait: an invitation, a confirmed address, a resumed organization. */
const READ_EVERY_MS = 15_000;

/** How long Resend email waits after each send. */
const RESEND_WAIT_SECONDS = 60;

/**
 * `/welcome`: a signed-in person with nowhere to go yet, decided by `/api/auth/me` — read now, again every
 * 15 seconds and whenever the tab comes back. Their address to confirm; the waiting state while Cruise is invite-only; the
 * organization wizard while sign-up is OPEN; Cruise not open for new organizations yet (CLOSED); their
 * organizations all suspended. A member with open invitations from other organizations sees them here too (the
 * switcher's "Invitations (n)" opens this page), with the way back; a member with none goes on to their project.
 */
export function WelcomePage() {
  const user = useAuth((s) => (s.userFresh ? s.user : null));
  // Set the moment an accept's own readMe() is under way: suppresses the Navigate below so "/" never mounts with the
  // pre-clear cache in between — InvitedCards' afterAccept takes the tab to redirectTo itself once it has cleared it.
  const accepting = useRef(false);

  useEffect(() => {
    void readMe();
    const timer = setInterval(() => void readMe(), READ_EVERY_MS);
    const onFocus = () => void readMe();
    window.addEventListener("focus", onFocus);
    return () => {
      clearInterval(timer);
      window.removeEventListener("focus", onFocus);
      stopReadingMe();
    };
  }, []);

  if (!user) return <PageSkeleton />;
  const memberships = user.organizations ?? [];
  if (memberships.length > 0 && (user.invitations ?? []).length > 0) return <InvitedCards user={user} accepting={accepting} />;
  if (memberships.some((membership) => membership.status === "ACTIVE")) return accepting.current ? null : <Navigate to="/" replace />;
  // Their organizations, none of them active: what the first one is, and who to ask.
  if (memberships.length > 0) {
    return (
      <WelcomeCard title={notActiveTitle(memberships[0])} email={user.email}>
        <p className="text-sm text-gray-600">{NOT_ACTIVE_HINT}</p>
      </WelcomeCard>
    );
  }
  switch (user.onboarding) {
    case "VERIFY_EMAIL":
      return <ConfirmEmail email={user.email} />;
    case "INVITED":
      return <InvitedCards user={user} accepting={accepting} />;
    case "WAIT_FOR_INVITATION":
      return <WaitingForInvitation email={user.email} />;
    case "CREATE_ORGANIZATION":
      return <CreateOrganizationCard email={user.email} />;
    default:
      return (
        <WelcomeCard title="Cruise isn't open for new organizations yet" email={user.email}>
          <p className="text-sm text-gray-600">You're signed in as {user.email}.</p>
        </WelcomeCard>
      );
  }
}

/** The card of a person with no organization: the logo, a heading, what to do, and the way out at its foot. A platform
 *  ADMIN sees "Platform admin" here too — this page has no sidebar, so otherwise they would have no in-app way to
 *  `/admin` while they belong to no organization. */
function WelcomeCard({ title, email, children, extra }: { title: string; email: string; children: ReactNode; extra?: ReactNode }) {
  const navigate = useNavigate();
  const logout = useAuth((s) => s.logout);
  const isAdmin = useAuth((s) => s.user?.roles.includes("ADMIN") ?? false);
  const signOut = () => {
    logout();
    navigate(ACCOUNT_ROUTES.signIn);
  };
  return (
    // Like the sign-in pages: a card on a computer, the bare page on a phone.
    <div className="flex min-h-dvh items-start justify-center bg-gray-50 px-5 pb-10 pt-8 tablet:items-center tablet:px-4 tablet:py-12">
      <main
        className="w-full max-w-[480px] pb-7 tablet:rounded-xl tablet:border tablet:border-gray-200 tablet:bg-surface tablet:px-9 tablet:pt-9"
        aria-label={`Signed in as ${email}`}
      >
        <CruiseLogo />
        <h1 className="mb-2 mt-8 text-2xl font-semibold text-gray-900">{title}</h1>
        {children}
        <div className="mt-7 flex flex-wrap items-center justify-between gap-3 border-t border-gray-200 pt-5">
          <button
            type="button"
            onClick={signOut}
            className="-ml-3 inline-flex h-9 items-center gap-2 rounded-lg px-3 text-sm font-medium text-gray-700 hover:bg-gray-50"
          >
            <LogOut className="h-4 w-4" aria-hidden="true" />
            Sign out
          </button>
          <div className="flex flex-wrap items-center gap-3">
            {isAdmin && (
              <Link
                to={ADMIN_ROUTES.organizations}
                className="inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
              >
                Platform admin
              </Link>
            )}
            {extra}
          </div>
        </div>
      </main>
    </div>
  );
}

/** A signed-in password account whose address is not confirmed sees only this. */
function ConfirmEmail({ email }: { email: string }) {
  const [wait, startWait] = useCountdown();
  const [note, setNote] = useState<string | null>(null);

  const resend = async () => {
    setNote(null);
    try {
      await accountApi.resendConfirmation(email);
      setNote(`We sent a new link to ${email}.`);
      startWait(RESEND_WAIT_SECONDS);
    } catch (err) {
      setNote(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not send the email again."));
    }
  };

  return (
    <WelcomeCard
      title="Confirm your email"
      email={email}
      extra={
        <button
          type="button"
          onClick={() => void resend()}
          disabled={wait > 0}
          className="inline-flex h-9 items-center gap-2 rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
        >
          <Mail className="h-4 w-4" aria-hidden="true" />
          {wait > 0 ? `Resend email (${wait} s)` : "Resend email"}
        </button>
      }
    >
      <p className="text-sm text-gray-600">
        We sent a link to <strong className="font-semibold text-gray-900">{email}</strong>. It is valid for 24 hours.
      </p>
      {note && <p className="mt-3 text-sm text-gray-700">{note}</p>}
    </WelcomeCard>
  );
}

/** Sign-up mode OPEN: nothing stands between this person and their own organization. */
function CreateOrganizationCard({ email }: { email: string }) {
  return (
    <WelcomeCard title="Create your organization" email={email}>
      <p className="text-sm text-gray-600">Make one to start your first project — it takes about a minute.</p>
      <Link
        to={ACCOUNT_ROUTES.newOrganization}
        className="mt-5 inline-flex h-10 w-full items-center justify-center rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500"
      >
        Create your organization
      </Link>
    </WelcomeCard>
  );
}

/** Waiting: Cruise is invite-only; the page takes the person in once an invitation reaches their address. */
function WaitingForInvitation({ email }: { email: string }) {
  const navigate = useNavigate();
  const logout = useAuth((s) => s.logout);
  const [copied, setCopied] = useState(false);
  const copy = () => {
    void navigator.clipboard?.writeText(email).then(() => setCopied(true));
  };
  const anotherAccount = () => {
    logout();
    navigate(ACCOUNT_ROUTES.signIn);
  };

  return (
    <WelcomeCard
      title="Waiting for an invitation"
      email={email}
      extra={
        <button
          type="button"
          onClick={anotherAccount}
          className="inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
        >
          Use another account
        </button>
      }
    >
      <p className="text-sm text-gray-600">Cruise is invite-only for now. Ask your organization's manager to invite this exact address.</p>
      <div className="mt-5 flex flex-wrap items-center justify-between gap-3 rounded-[10px] border border-gray-200 bg-gray-50 py-3 pl-4 pr-3">
        <div className="min-w-0">
          <p className="text-xs text-gray-500">You're signed in as</p>
          <p className="break-all text-[15px] font-semibold text-gray-900">{email}</p>
        </div>
        <button
          type="button"
          onClick={copy}
          className="inline-flex h-9 items-center gap-2 rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
        >
          <Copy className="h-4 w-4" aria-hidden="true" />
          {copied ? "Copied" : "Copy email"}
        </button>
      </div>
      <p role="status" className="mt-4 flex items-start gap-2.5 text-[13px] text-gray-600">
        <span aria-hidden="true" className="mt-0.5 inline-grid h-4 w-4 flex-none place-items-center rounded-full bg-blue-100">
          <span className="h-2 w-2 rounded-full bg-blue-600" />
        </span>
        We'll take you in as soon as an invitation arrives — this page checks by itself.
      </p>
    </WelcomeCard>
  );
}

function daysUntil(iso: string): number {
  return Math.ceil((new Date(iso).getTime() - Date.now()) / 86_400_000);
}

/** `INVITED`: a card per open invitation — Accept / Decline by id (no token needed) — then, where the
 *  person may make one, a way to make an organization instead. A member has the way back to their own too. */
function InvitedCards({ user, accepting }: { user: UserResponse; accepting: MutableRefObject<boolean> }) {
  const invitations = user.invitations ?? [];
  const member = (user.organizations ?? []).some((membership) => membership.status === "ACTIVE");
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const accept = useAcceptInvitation();
  const decline = useDeclineInvitation();
  const [busyId, setBusyId] = useState<string | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const { data: options } = useQuery({ queryKey: ["auth-options"], queryFn: authApi.options, staleTime: 300_000, retry: false });

  const afterAccept = async (result: AcceptResponse) => {
    accepting.current = true;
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

  const doAccept = (id: string) => {
    setBusyId(id);
    setErrors((e) => ({ ...e, [id]: "" }));
    accept.mutate(
      { invitationId: id },
      {
        onSuccess: (result) => void afterAccept(result),
        onError: (err) => {
          // Gone since the last poll (someone else revoked it, or it just expired): drop its card now, not up to 15 s
          // from now — readMe() answers without this invitation and the list re-renders without it.
          if (invitationClosed(err)) void readMe();
          setErrors((e) => ({ ...e, [id]: tooManyAttempts(err) ?? apiErrorMessage(err, "Could not accept the invitation.") }));
        },
        onSettled: () => setBusyId(null),
      },
    );
  };

  const doDecline = (id: string) => {
    setBusyId(id);
    decline.mutate(
      { invitationId: id },
      {
        onSuccess: () => {
          clearInvitationToken();
          void readMe();
        },
        onError: (err) => setErrors((e) => ({ ...e, [id]: tooManyAttempts(err) ?? apiErrorMessage(err, "Could not decline the invitation.") })),
        onSettled: () => setBusyId(null),
      },
    );
  };

  const title = invitations.length === 1 ? `You're invited to ${invitations[0].organizationName}` : `You have ${invitations.length} invitations`;
  // The server says whether the person may make an organization; an older one, by the sign-up mode alone.
  const canCreate = user.canCreateOrganization ?? options?.signupMode === "OPEN";

  return (
    <WelcomeCard
      title={title}
      email={user.email}
      extra={
        member ? (
          <Link
            to="/"
            className="inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
          >
            Back to Cruise
          </Link>
        ) : undefined
      }
    >
      <div className="space-y-4">
        {invitations.map((inv) => (
          <div key={inv.id} className="rounded-lg border border-gray-200 p-4">
            <p className="text-sm text-gray-900">
              <strong className="font-semibold">{inv.invitedBy ?? "Someone"}</strong> invited you to{" "}
              <strong className="font-semibold">{inv.organizationName}</strong>
            </p>
            <span className="mt-2 inline-block rounded-full bg-gray-100 px-2.5 py-1 text-xs font-semibold text-gray-700">
              {ORG_ROLE_LABELS[inv.orgRole]}
            </span>
            {inv.projects.length > 0 && (
              <ul className="mt-3 space-y-1">
                {inv.projects.map((p) => (
                  <li key={p.key} className="flex items-center justify-between gap-3 text-[13px] text-gray-700">
                    <span className="truncate">{p.name}</span>
                    <span className="shrink-0 text-gray-500">{rolesLabel(p.roles)}</span>
                  </li>
                ))}
              </ul>
            )}
            {errors[inv.id] && <p className="mt-2 whitespace-pre-line text-xs text-red-700">{errors[inv.id]}</p>}
            <div className="mt-3 flex gap-2">
              <button
                type="button"
                onClick={() => doDecline(inv.id)}
                disabled={busyId === inv.id}
                className="h-9 rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
              >
                Decline
              </button>
              <button
                type="button"
                onClick={() => doAccept(inv.id)}
                disabled={busyId === inv.id}
                className="h-9 rounded-lg bg-blue-600 px-3.5 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
              >
                {busyId === inv.id && accept.isPending ? "Accepting…" : "Accept invitation"}
              </button>
            </div>
            <p className="mt-2 text-xs text-gray-500">Expires in {Math.max(daysUntil(inv.expiresAt), 0)} day{daysUntil(inv.expiresAt) === 1 ? "" : "s"}</p>
          </div>
        ))}
      </div>
      {canCreate && (
        <p className="mt-4 text-center text-sm text-gray-600">
          Or{" "}
          <Link to={ACCOUNT_ROUTES.newOrganization} className="font-medium text-blue-700 hover:text-blue-900">
            {member ? "create an organization of your own" : "create your own organization"}
          </Link>
        </p>
      )}
    </WelcomeCard>
  );
}
