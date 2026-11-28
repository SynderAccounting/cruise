import { useState, type FormEvent } from "react";
import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { accountApi, tooManyAttempts } from "@/features/account/api";
import { AuthCard, AuthLayout, Notice, SubmitButton, TextField } from "@/features/account/AuthLayout";
import { authApi } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { peekCliLogin } from "@/shared/cliLogin";
import { ACCOUNT_ROUTES, signInResumingCli } from "@/shared/routes";

/**
 * `/forgot-password`: one address, and the same answer for any — "If an account exists for it, we sent a
 * link". A Google-only account may set a password this way. Reached from a CLI sign-in, "Back to sign in" goes back to it.
 */
export function ForgotPasswordPage() {
  const { data: options } = useQuery({ queryKey: ["auth-options"], queryFn: authApi.options, staleTime: 300_000, retry: false });
  const [backToSignIn] = useState(() => (peekCliLogin() ? signInResumingCli() : ACCOUNT_ROUTES.signIn));
  const [email, setEmail] = useState("");
  const [sentTo, setSentTo] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      setSentTo((await accountApi.forgotPassword(email.trim())).email);
    } catch (err) {
      setError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not send the link."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <AuthLayout>
      <AuthCard title="Reset your password">
        {sentTo ? (
          <>
            <Notice tone="success">If an account exists for {sentTo}, we sent a link. It is valid for 1 hour.</Notice>
            {options && !options.emailDelivery && (
              <Notice tone="warning">Email delivery isn't set up on this Cruise yet — ask the Cruise team.</Notice>
            )}
          </>
        ) : (
          <form onSubmit={submit} className="flex flex-col gap-4">
            {error && <Notice tone="error">{error}</Notice>}
            <TextField id="forgot-email" label="Email" type="email" value={email} onChange={setEmail} autoComplete="email" disabled={busy} />
            <SubmitButton busy={busy} label="Send the link" busyLabel="Sending…" />
          </form>
        )}
        <p className="mt-6 text-center text-sm text-gray-600">
          <Link to={backToSignIn} className="font-medium text-blue-700 hover:text-blue-900">
            Back to sign in
          </Link>
        </p>
      </AuthCard>
    </AuthLayout>
  );
}
