import { useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router-dom";
import { accountApi, passwordProblem, refusalCode, takeLinkToken, tooManyAttempts } from "@/features/account/api";
import { AuthCard, AuthLayout, Notice, PasswordField, SubmitButton, TextField } from "@/features/account/AuthLayout";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth } from "@/shared/hooks/useAuth";
import { ACCOUNT_ROUTES } from "@/shared/routes";

/**
 * `/verify-email#token=…`: "Choose a password". Sending it confirms the address and makes the
 * password the account's — the password of whoever opened the link, the mailbox's owner. Opening the page sends nothing,
 * so a mail scanner that follows the link confirms nothing and chooses nothing. Then the person signs in with it. An
 * expired or unknown link offers a new one. A link of an address its organization's Google Workspace manages sets nothing:
 * the page sends the person to Google.
 */
export function VerifyEmailPage() {
  const navigate = useNavigate();
  const [token] = useState(() => takeLinkToken(ACCOUNT_ROUTES.verifyEmail));
  const [password, setPassword] = useState("");
  const [repeated, setRepeated] = useState("");
  const [problems, setProblems] = useState<{ password?: string; repeated?: string }>({});
  const [refusal, setRefusal] = useState<"expired" | "invalid" | "google" | null>(token ? null : "invalid");
  const [confirmedBefore, setConfirmedBefore] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    const own = {
      password: passwordProblem(password) ?? undefined,
      repeated: repeated !== password ? "The passwords don't match" : undefined,
    };
    setProblems(own);
    if (own.password || own.repeated) return;
    setBusy(true);
    try {
      const verified = await accountApi.verifyEmail(token, password);
      if (verified.status === "ALREADY_VERIFIED") {
        setConfirmedBefore(verified.email);
        return;
      }
      navigate(`${ACCOUNT_ROUTES.signIn}?verified=1&email=${encodeURIComponent(verified.email)}`, { replace: true });
    } catch (err) {
      const code = refusalCode(err);
      if (code === "TOKEN_EXPIRED") setRefusal("expired");
      else if (code === "TOKEN_INVALID") setRefusal("invalid");
      else if (code === "USE_GOOGLE") setRefusal("google");
      else setError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not confirm your email."));
    } finally {
      setBusy(false);
    }
  };

  if (confirmedBefore) {
    return (
      <AuthLayout>
        <AuthCard title="Choose a password">
          <Notice tone="info">{confirmedBefore} was confirmed before, and its password was not changed.</Notice>
          <p className="text-center text-sm text-gray-600">
            <Link to={ACCOUNT_ROUTES.signIn} className="font-medium text-blue-700 hover:text-blue-900">
              Sign in
            </Link>
            {" or "}
            <Link to={ACCOUNT_ROUTES.forgotPassword} className="font-medium text-blue-700 hover:text-blue-900">
              set a new password
            </Link>
            .
          </p>
        </AuthCard>
      </AuthLayout>
    );
  }

  if (refusal === "google") {
    return (
      <AuthLayout>
        <AuthCard title="Sign in with Google">
          <Notice tone="info">This address signs in with Google. Continue with Google, using your Workspace account.</Notice>
          <p className="text-center text-sm text-gray-600">
            <Link to={ACCOUNT_ROUTES.signIn} className="font-medium text-blue-700 hover:text-blue-900">
              Go to sign in
            </Link>
          </p>
        </AuthCard>
      </AuthLayout>
    );
  }

  if (refusal) {
    return (
      <AuthLayout>
        <AuthCard title="Confirm your email">
          <Notice tone="error">{refusal === "expired" ? "This link has expired or was already used." : "This link isn't valid."}</Notice>
          <NewLink />
        </AuthCard>
      </AuthLayout>
    );
  }

  return (
    <AuthLayout>
      <AuthCard title="Choose a password">
        <p className="mb-4 text-sm text-gray-600">Choose the password you'll sign in with. Setting it confirms your email address.</p>
        <form onSubmit={submit} noValidate className="flex flex-col gap-4">
          {error && <Notice tone="error">{error}</Notice>}
          <PasswordField
            id="verify-password"
            label="Password"
            value={password}
            onChange={setPassword}
            autoComplete="new-password"
            disabled={busy}
            hint="12 to 64 characters"
            error={problems.password}
          />
          <PasswordField
            id="verify-repeated"
            label="Confirm password"
            value={repeated}
            onChange={setRepeated}
            autoComplete="new-password"
            disabled={busy}
            error={problems.repeated}
          />
          <SubmitButton busy={busy} label="Set password" busyLabel="Setting password…" />
        </form>
      </AuthCard>
    </AuthLayout>
  );
}

/**
 * A new confirmation link for an address typed here — the signed-in person's to begin with. The answer is the same for any
 * address; only one waiting to be confirmed gets a link.
 */
function NewLink() {
  const signedInAs = useAuth((s) => s.user?.email ?? "");
  const [email, setEmail] = useState(signedInAs);
  const [note, setNote] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const send = async (e: FormEvent) => {
    e.preventDefault();
    setNote(null);
    setBusy(true);
    try {
      const sent = await accountApi.resendConfirmation(email.trim());
      setNote(`If ${sent.email} is waiting to be confirmed, we sent it a new link. It is valid for 24 hours.`);
    } catch (err) {
      setNote(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not send a new link."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={send} className="flex flex-col gap-4">
      {note && <Notice tone="info">{note}</Notice>}
      <TextField id="verify-resend-email" label="Email" type="email" value={email} onChange={setEmail} autoComplete="email" disabled={busy} />
      <SubmitButton busy={busy} label="Send a new link" busyLabel="Sending…" />
    </form>
  );
}
