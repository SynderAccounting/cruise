import { useState, type FormEvent, type ReactNode } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { Terminal } from "lucide-react";
import { authApi, domainRefusal } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { loopbackUrl, takeCliLogin, type CliLogin } from "@/shared/cliLogin";
import { useAuth } from "@/shared/hooks/useAuth";
import { hasPendingInvitation } from "@/shared/invitationLink";
import { ACCOUNT_ROUTES } from "@/shared/routes";
import { accountApi, providerOf, PROVIDER_NAMES, signInErrorText, statusOf, tooManyAttempts } from "./api";
import { AuthCard, AuthLayout, Notice, OrDivider, PasswordField, ProviderButtons, SubmitButton, TextField } from "./AuthLayout";

/**
 * SignIn: Continue with Google, or an email and a password. On the CLI page ([cli]) the same card under a
 * strip saying so: Google goes the way it always went, and a password sign-in asks the portal for a one-time code and
 * hands it to the CLI's loopback — the browser keeps no tokens of the CLI's. A page that resumed a pending CLI sign-in
 * offers a way out of it ([onLeaveCli]).
 */
export function SignInForm({ cli, onLeaveCli }: { cli?: CliLogin; onLeaveCli?: () => void }) {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { setTokens, setUser } = useAuth();
  const [email, setEmail] = useState(searchParams.get("email") ?? "");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: options } = useQuery({ queryKey: ["auth-options"], queryFn: authApi.options, staleTime: 300_000, retry: false });
  // A new installation with no account yet: the setup page makes its first administrator.
  const { data: setupNeeded } = useQuery({ queryKey: ["first-admin-needed"], queryFn: accountApi.firstAdminNeeded, retry: false, enabled: !cli });

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      const tokens = await authApi.login({ email, password });
      if (cli) {
        const code = await accountApi.cliCode(tokens.accessToken);
        takeCliLogin();
        window.location.replace(loopbackUrl(cli.port, { code, state: cli.state }));
        return;
      }
      setTokens(tokens.accessToken, tokens.refreshToken);
      setUser(await authApi.me());
      // An invitation saved while signing in takes the browser back to it instead of its usual landing page.
      navigate(hasPendingInvitation() ? ACCOUNT_ROUTES.invite : "/");
    } catch (err) {
      setError(
        tooManyAttempts(err) ??
          (statusOf(err) === 401
            ? "Wrong email or password. If you signed up with Google, GitHub or Atlassian, continue with it."
            : apiErrorMessage(err, "Sign-in failed.")),
      );
    } finally {
      setBusy(false);
    }
  };

  return (
    <AuthLayout>
      <AuthCard title="Sign in to Cruise">
        {cli && (
          <div className="mb-5 flex items-center gap-2 rounded-lg border border-gray-200 bg-gray-50 px-3 py-2 text-sm text-gray-700">
            <Terminal className="h-4 w-4 text-gray-500" aria-hidden="true" />
            Signing in to the Cruise CLI
          </div>
        )}
        {cli && onLeaveCli && (
          <p className="-mt-3 mb-5 text-sm text-gray-600">
            Not the CLI?{" "}
            <button type="button" onClick={onLeaveCli} className="font-medium text-blue-700 hover:text-blue-900">
              Sign in here
            </button>
          </p>
        )}
        {!cli && setupNeeded && (
          <Notice tone="info">
            <strong className="font-semibold">No account exists yet.</strong>{" "}
            <Link to={ACCOUNT_ROUTES.setup} className="font-medium text-blue-700 hover:text-blue-900">
              Make the first administrator
            </Link>{" "}
            with the setup code from the portal's log.
          </Notice>
        )}
        {!cli && <PageNotices domains={domainRefusal(options)} />}
        <ProviderButtons providers={options?.providers} />
        {options?.providers?.length !== 0 && <OrDivider />}
        <form onSubmit={submit} className="flex flex-col gap-4">
          {error && <Notice tone="error">{error}</Notice>}
          <TextField id="signin-email" label="Email" type="email" value={email} onChange={setEmail} autoComplete="email" disabled={busy} placeholder="name@company.com" />
          <PasswordField
            id="signin-password"
            label="Password"
            value={password}
            onChange={setPassword}
            autoComplete="current-password"
            disabled={busy}
            aside={
              <Link to={ACCOUNT_ROUTES.forgotPassword} className="text-[13px] font-medium text-blue-700 hover:text-blue-900">
                Forgot password?
              </Link>
            }
          />
          <SubmitButton busy={busy} label="Sign in" busyLabel="Signing in…" />
        </form>
        {!cli && options?.signUp && (
          <p className="mt-6 text-center text-sm text-gray-600">
            New to Cruise?{" "}
            <Link to={ACCOUNT_ROUTES.signUp} className="font-medium text-blue-700 hover:text-blue-900">
              Create an account
            </Link>
          </p>
        )}
      </AuthCard>
      {!cli && (
        <p className="max-w-[400px] text-center text-[13px] text-gray-500">
          Have an invitation? Sign in or create an account with the address it was sent to.
        </p>
      )}
    </AuthLayout>
  );
}

/** What the address says happened before this page: a refused sign-in, an expired session, a confirmed address, a new password. */
function PageNotices({ domains }: { domains: string }) {
  const [searchParams] = useSearchParams();
  const notices: ReactNode[] = [];
  if (searchParams.get("expired")) notices.push(<Notice key="expired" tone="warning">Your session has expired. Please sign in again.</Notice>);
  const provider = providerOf(searchParams.get("provider"));
  const refused = signInErrorText(searchParams.get("error") ?? "", domains, provider);
  if (refused) notices.push(<Notice key="error" tone="error">{refused}</Notice>);
  // A sign-in whose address the service does not vouch for waits for the mailed link.
  const checkEmail = providerOf(searchParams.get("check_email"));
  if (checkEmail) {
    notices.push(
      <Notice key="check-email" tone="info">
        <strong className="font-semibold">Check your email.</strong> We sent a link to {searchParams.get("to") ?? "your address"}. Open it in
        this browser within 30 minutes to finish signing in with {PROVIDER_NAMES[checkEmail]}.
      </Notice>,
    );
  }
  if (searchParams.get("verified")) notices.push(<Notice key="verified" tone="success">Email confirmed and password set — sign in to continue.</Notice>);
  if (searchParams.get("reset")) notices.push(<Notice key="reset" tone="success">Password changed — sign in with your new password.</Notice>);
  return <>{notices}</>;
}
