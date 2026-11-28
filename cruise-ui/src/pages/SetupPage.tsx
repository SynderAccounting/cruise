import { useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { accountApi, passwordProblem, refusalCode, tooManyAttempts } from "@/features/account/api";
import { AuthCard, AuthLayout, Notice, PasswordField, SubmitButton, TextField } from "@/features/account/AuthLayout";
import { authApi } from "@/shared/api/auth";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth } from "@/shared/hooks/useAuth";
import { ACCOUNT_ROUTES } from "@/shared/routes";

/**
 * `/setup`: a new installation's first platform administrator. While the portal holds no account, its start writes a
 * one-time setup code to its log; whoever started it enters the code here with the administrator's address and password,
 * and is signed in. Once any account exists the page only says so and points to sign-in — the server refuses the form too.
 */
export function SetupPage() {
  const navigate = useNavigate();
  const { setTokens, setUser } = useAuth();
  const { data: needed, isLoading } = useQuery({ queryKey: ["first-admin-needed"], queryFn: accountApi.firstAdminNeeded, retry: false });
  const [code, setCode] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [problems, setProblems] = useState<{ code?: string; email?: string; password?: string }>({});
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    const own = {
      code: code.trim() ? undefined : "Copy the setup code from the portal's log",
      password: passwordProblem(password) ?? undefined,
    };
    setProblems(own);
    if (own.code || own.password) return;
    setBusy(true);
    try {
      const tokens = await accountApi.createFirstAdmin({ code, email, password });
      setTokens(tokens.accessToken, tokens.refreshToken);
      setUser(await authApi.me());
      navigate("/", { replace: true });
    } catch (err) {
      const refusal = refusalCode(err);
      const message = apiErrorMessage(err, "Could not make the administrator.");
      if (refusal === "SETUP_DONE") setDone(true);
      else if (refusal === "SETUP_CODE_WRONG") setProblems({ code: message });
      else if (refusal === "DOMAIN_NOT_ALLOWED") setProblems({ email: message });
      else if (refusal === "PASSWORD_REFUSED") setProblems({ password: message });
      else setError(tooManyAttempts(err) ?? message);
    } finally {
      setBusy(false);
    }
  };

  if (done || needed === false) {
    return (
      <AuthLayout>
        <AuthCard title="Cruise is set up">
          <Notice tone="info">This portal has its administrator already.</Notice>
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
      <AuthCard title="Set up Cruise">
        <p className="mb-5 text-sm text-gray-600">
          No account exists yet. Make the first administrator: the setup code is in the portal's log, on the line that starts
          with <span className="font-medium text-gray-800">Setup code</span> —{" "}
          <code className="rounded bg-gray-100 px-1 py-0.5 text-[13px] text-gray-800">docker compose logs cruise-service</code> shows it.
        </p>
        <form onSubmit={submit} className="flex flex-col gap-4">
          {error && <Notice tone="error">{error}</Notice>}
          <TextField
            id="setup-code"
            label="Setup code"
            value={code}
            onChange={setCode}
            autoComplete="off"
            disabled={busy || isLoading}
            placeholder="XXXX-XXXX-XXXX"
            error={problems.code}
          />
          <TextField
            id="setup-email"
            label="Administrator's email"
            type="email"
            value={email}
            onChange={setEmail}
            autoComplete="email"
            disabled={busy || isLoading}
            placeholder="name@company.com"
            error={problems.email}
          />
          <PasswordField
            id="setup-password"
            label="Password"
            value={password}
            onChange={setPassword}
            autoComplete="new-password"
            disabled={busy || isLoading}
            hint="12 to 64 characters"
            error={problems.password}
          />
          <SubmitButton busy={busy} label="Make administrator" busyLabel="Making administrator…" />
        </form>
      </AuthCard>
    </AuthLayout>
  );
}
