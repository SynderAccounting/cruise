import { useEffect, useState, type FormEvent } from "react";
import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { Loader2, Mail } from "lucide-react";
import { accountApi, fieldErrors, refusalCode, tooManyAttempts } from "@/features/account/api";
import { AuthCard, AuthLayout, Notice, OrDivider, ProviderButtons, SubmitButton, TextField } from "@/features/account/AuthLayout";
import { useCountdown } from "@/features/account/countdown";
import { authApi, type AuthOptions } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { takeCliLogin } from "@/shared/cliLogin";
import { ACCOUNT_ROUTES } from "@/shared/routes";

/** How long Resend email waits after each send. */
const RESEND_WAIT_SECONDS = 60;

/**
 * `/signup`: Signup. Google, or a name and a work email — no password: the mailed link's page
 * sets it, so only whoever reads the mailbox chooses one. Then "Check your inbox", whatever the address — the answer never
 * says whether it has an account. While the sign-up mode is CLOSED the page says so, and there is no form. A CLI sign-in
 * still pending in the tab is dropped, as on a plain visit to `/login`: a Google sign-in started here is
 * the browser's own, and never hands its code to the CLI's loopback.
 */
export function SignupPage() {
  const { data: options, refetch } = useQuery({ queryKey: ["auth-options"], queryFn: authApi.options, staleTime: 300_000, retry: false });
  const [sentTo, setSentTo] = useState<string | null>(null);

  useEffect(() => {
    takeCliLogin();
  }, []);

  if (!options) {
    return (
      <AuthLayout>
        <Loader2 className="h-6 w-6 animate-spin text-gray-400" aria-label="Loading" />
      </AuthLayout>
    );
  }
  if (!options.signUp) {
    return (
      <AuthLayout>
        <AuthCard title="Create your account">
          <Notice tone="info">Cruise isn't open for new accounts yet.</Notice>
          <AlreadyHaveAccount />
        </AuthCard>
      </AuthLayout>
    );
  }
  return (
    <AuthLayout>
      {sentTo ? (
        <CheckInbox email={sentTo} options={options} onDifferentEmail={() => setSentTo(null)} />
      ) : (
        <SignupForm options={options} onSent={setSentTo} onClosed={() => void refetch()} />
      )}
    </AuthLayout>
  );
}

function SignupForm({ options, onSent, onClosed }: { options: AuthOptions; onSent: (email: string) => void; onClosed: () => void }) {
  return (
    <AuthCard title="Create your account">
      <ProviderButtons providers={options.providers} />
      {options.providers.length > 0 && <OrDivider />}
      <SignupFields options={options} onSent={onSent} onClosed={onClosed} />
      <AlreadyHaveAccount />
    </AuthCard>
  );
}

/**
 * Name and address, no password (the mailed link's page sets it) — the form itself, with no card or Google button
 * around it. `/signup` wraps it in [SignupForm] above; Invitation (`/invite`) embeds it directly inside
 * its own card with [fixedEmail] set to the invitation's address (not editable) and [invitationToken] so the account
 * is made for that address even while sign-up is CLOSED.
 */
export function SignupFields({
  options,
  fixedEmail,
  invitationToken,
  onSent,
  onClosed,
}: {
  options: AuthOptions;
  fixedEmail?: string;
  invitationToken?: string;
  onSent: (email: string) => void;
  onClosed?: () => void;
}) {
  const [name, setName] = useState("");
  const [email, setEmail] = useState(fixedEmail ?? "");
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    const address = (fixedEmail ?? email).trim();
    const own: Record<string, string> = {};
    if (!name.trim()) own.name = "Enter your name";
    else if (name.trim().length > 100) own.name = "A name of 100 characters at most";
    if (!/^[^\s@]+@[^\s@]+$/.test(address)) own.email = "Enter a valid email address";
    setErrors(own);
    if (Object.keys(own).length > 0) return;
    setBusy(true);
    try {
      const sent = await accountApi.signUp({ name: name.trim(), email: address, invitationToken });
      onSent(sent.email);
    } catch (err) {
      if (refusalCode(err) === "SIGNUP_CLOSED") onClosed?.();
      setErrors(fieldErrors(err));
      setError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not create the account."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-4">
      {error && <Notice tone="error">{error}</Notice>}
      <TextField id="signup-name" label="Name" value={name} onChange={setName} autoComplete="name" disabled={busy} error={errors.name} />
      {fixedEmail ? (
        <div>
          <span className="mb-1.5 block text-[13px] font-medium text-gray-700">Email</span>
          <p className="input flex h-11 items-center bg-gray-50 text-gray-700 tablet:h-10">{fixedEmail}</p>
        </div>
      ) : (
        <TextField id="signup-email" label="Work email" type="email" value={email} onChange={setEmail} autoComplete="email" disabled={busy} error={errors.email} />
      )}
      <SubmitButton busy={busy} label="Create account" busyLabel="Creating account…" />
      <TermsLine options={options} />
    </form>
  );
}

/** The Terms and the Privacy Policy, each linked while its address is set, and the line hidden while neither is. */
function TermsLine({ options }: { options: AuthOptions }) {
  const terms = options.termsUrl ? (
    <a href={options.termsUrl} target="_blank" rel="noopener noreferrer" className="font-medium text-blue-700 hover:text-blue-900">
      Terms
    </a>
  ) : null;
  const privacy = options.privacyUrl ? (
    <a href={options.privacyUrl} target="_blank" rel="noopener noreferrer" className="font-medium text-blue-700 hover:text-blue-900">
      Privacy Policy
    </a>
  ) : null;
  if (!terms && !privacy) return null;
  return (
    <p className="text-center text-xs text-gray-500">
      By creating an account you agree to the {terms}
      {terms && privacy && " and the "}
      {privacy}.
    </p>
  );
}

function AlreadyHaveAccount() {
  return (
    <p className="mt-6 text-center text-sm text-gray-600">
      Already have an account?{" "}
      <Link to={ACCOUNT_ROUTES.signIn} className="font-medium text-blue-700 hover:text-blue-900">
        Sign in
      </Link>
    </p>
  );
}

/**
 * "Check your inbox": the link went to [email] — or would have, had it no account — and its page lets them choose their
 * password; Resend waits a minute after each send.
 */
function CheckInbox({ email, options, onDifferentEmail }: { email: string; options: AuthOptions; onDifferentEmail: () => void }) {
  const [wait, startWait] = useCountdown(RESEND_WAIT_SECONDS);
  const [note, setNote] = useState<string | null>(null);
  const [sending, setSending] = useState(false);

  const resend = async () => {
    setNote(null);
    setSending(true);
    try {
      await accountApi.resendConfirmation(email);
      startWait(RESEND_WAIT_SECONDS);
    } catch (err) {
      setNote(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not send the email again."));
    } finally {
      setSending(false);
    }
  };

  return (
    <main className="w-full max-w-[400px] rounded-xl border border-gray-200 bg-surface px-6 pb-6 pt-7 text-center">
      <span aria-hidden="true" className="inline-grid h-12 w-12 place-items-center rounded-full bg-blue-50 text-blue-700">
        <Mail className="h-5 w-5" />
      </span>
      <h1 className="mb-2 mt-4 text-lg font-semibold text-gray-900">Check your inbox</h1>
      <p className="text-sm text-gray-600">
        We sent a link to <strong className="font-semibold text-gray-900">{email}</strong>. Open it to choose your password — it
        is valid for 24 hours.
      </p>
      {!options.emailDelivery && (
        <p className="mt-3 text-sm text-yellow-800">Email delivery isn't set up on this Cruise yet — ask the Cruise team.</p>
      )}
      {note && <p className="mt-3 text-sm text-red-700">{note}</p>}
      <div className="mt-6 flex flex-col gap-2">
        <button
          type="button"
          onClick={() => void resend()}
          disabled={wait > 0 || sending}
          className="h-10 w-full rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
        >
          {wait > 0 ? `Resend email (${wait} s)` : "Resend email"}
        </button>
        <button type="button" onClick={onDifferentEmail} className="h-10 w-full rounded-lg px-4 text-sm font-medium text-gray-700 hover:bg-gray-50">
          Use a different email
        </button>
      </div>
    </main>
  );
}
