import { useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { accountApi, refusalCode, takeLinkToken, tooManyAttempts } from "@/features/account/api";
import { AuthCard, AuthLayout, Notice } from "@/features/account/AuthLayout";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { ACCOUNT_ROUTES } from "@/shared/routes";

/**
 * `/sign-in/confirm#token=…`: the mailed link of a sign-in whose service does not vouch for the address —
 * Atlassian's. Opening the page sends nothing, so a mail scanner that follows the link signs nobody in; Continue sends the
 * token, which the portal takes only from the browser that started the sign-in. What comes back is the one-time code
 * `/oauth2/callback` exchanges — that page also hands it to the Cruise CLI when the CLI started the sign-in.
 */
export function ConfirmSignInPage() {
  const navigate = useNavigate();
  const [token] = useState(() => takeLinkToken(ACCOUNT_ROUTES.confirmSignIn));
  const [refused, setRefused] = useState(!token);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const confirm = async () => {
    setError(null);
    setBusy(true);
    try {
      const code = await accountApi.confirmSignIn(token);
      navigate(`/oauth2/callback?code=${encodeURIComponent(code)}`, { replace: true });
    } catch (err) {
      const code = refusalCode(err);
      if (code === "TOKEN_EXPIRED" || code === "TOKEN_INVALID") setRefused(true);
      else setError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not finish signing in."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <AuthLayout>
      <AuthCard title="Finish signing in">
        {refused ? (
          <>
            <Notice tone="error">
              This link has expired, was used already, or was opened in another browser. Sign in again to get a new one — and open it
              in the browser you signed in from.
            </Notice>
            <Link
              to={ACCOUNT_ROUTES.signIn}
              className="flex h-11 w-full items-center justify-center rounded-lg border border-blue-600 bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500"
            >
              Back to sign in
            </Link>
          </>
        ) : (
          <>
            {error && <Notice tone="error">{error}</Notice>}
            <p className="mb-5 text-center text-sm text-gray-600">Your email is confirmed. Continue to open Cruise.</p>
            <button
              type="button"
              onClick={() => void confirm()}
              disabled={busy}
              className="h-11 w-full rounded-lg border border-blue-600 bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
            >
              {busy ? "Signing in…" : "Continue"}
            </button>
          </>
        )}
      </AuthCard>
    </AuthLayout>
  );
}
