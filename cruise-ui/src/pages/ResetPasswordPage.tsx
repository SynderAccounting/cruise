import { useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router-dom";
import { accountApi, passwordProblem, refusalCode, takeLinkToken, tooManyAttempts } from "@/features/account/api";
import { AuthCard, AuthLayout, Notice, PasswordField, SubmitButton } from "@/features/account/AuthLayout";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { ACCOUNT_ROUTES } from "@/shared/routes";

/**
 * `/reset-password#token=…`: a new password, 12 to 64 characters. The token is spent only by Set password —
 * a mail scanner opening the link burns nothing — and then the person signs in with it. A link of an address its
 * organization's Google Workspace manages sets nothing: the page sends the person to Google.
 */
export function ResetPasswordPage() {
  const navigate = useNavigate();
  const [token] = useState(() => takeLinkToken(ACCOUNT_ROUTES.resetPassword));
  const [password, setPassword] = useState("");
  const [problem, setProblem] = useState<string | undefined>();
  const [refusal, setRefusal] = useState<"expired" | "invalid" | "google" | null>(token ? null : "invalid");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    const own = passwordProblem(password) ?? undefined;
    setProblem(own);
    if (own) return;
    setBusy(true);
    try {
      const reset = await accountApi.resetPassword(token, password);
      navigate(`${ACCOUNT_ROUTES.signIn}?reset=1&email=${encodeURIComponent(reset.email)}`, { replace: true });
    } catch (err) {
      const code = refusalCode(err);
      if (code === "TOKEN_EXPIRED") setRefusal("expired");
      else if (code === "TOKEN_INVALID") setRefusal("invalid");
      else if (code === "USE_GOOGLE") setRefusal("google");
      else setError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not set the password."));
    } finally {
      setBusy(false);
    }
  };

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

  return (
    <AuthLayout>
      <AuthCard title="Set a new password">
        {refusal ? (
          <>
            <Notice tone="error">{refusal === "expired" ? "This link has expired — request a new one." : "This link isn't valid."}</Notice>
            <p className="text-center text-sm text-gray-600">
              <Link to={ACCOUNT_ROUTES.forgotPassword} className="font-medium text-blue-700 hover:text-blue-900">
                Request a new link
              </Link>
            </p>
          </>
        ) : (
          <form onSubmit={submit} className="flex flex-col gap-4">
            {error && <Notice tone="error">{error}</Notice>}
            <PasswordField
              id="reset-password"
              label="New password"
              value={password}
              onChange={setPassword}
              autoComplete="new-password"
              disabled={busy}
              hint="12 to 64 characters"
              error={problem}
            />
            <SubmitButton busy={busy} label="Set password" busyLabel="Setting password…" />
          </form>
        )}
      </AuthCard>
    </AuthLayout>
  );
}
