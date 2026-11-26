import { useEffect, useState } from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { SignInForm } from "@/features/account/SignInForm";
import { signInErrorText } from "@/features/account/api";
import { authApi, domainRefusal } from "@/shared/api/auth";
import { loopbackUrl, peekCliLogin, takeCliLogin } from "@/shared/cliLogin";
import { ACCOUNT_ROUTES, CLI_RESUME_PARAM } from "@/shared/routes";

/**
 * `/login`: SignIn. A CLI sign-in pending in this tab is resumed only on the way back from "Forgot
 * password?" (`?cli=1`), with a way out of it; any other visit drops it, so a later sign-in in the tab is
 * never handed to the CLI's loopback — nor to whatever listens on its port by then.
 */
export function LoginPage() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const resuming = searchParams.get(CLI_RESUME_PARAM) === "1" && !searchParams.has("error");
  const [cli, setCli] = useState(() => (resuming ? peekCliLogin() : null));

  // A CLI sign-in lands here with an error when Google or the portal refused it: report the failure to the CLI's loopback
  // listener and forget the pending record. The refusal goes in the page's own words (the domains it lets in, an
  // unverified or a closed sign-up), which the CLI shows instead of its own. Any other visit but the way back from
  // "Forgot password?" forgets the record too.
  useEffect(() => {
    if (!searchParams.has("error")) {
      if (searchParams.get(CLI_RESUME_PARAM) !== "1") takeCliLogin();
      return;
    }
    const pending = takeCliLogin();
    if (!pending) return;
    const error = searchParams.get("error") || "sign_in_failed";
    void (async () => {
      const domains = domainRefusal(await authApi.options().catch(() => undefined));
      const message = signInErrorText(error, domains);
      window.location.replace(loopbackUrl(pending.port, { error, state: pending.state, ...(message ? { message } : {}) }));
    })();
  }, [searchParams]);

  // "Not the CLI? Sign in here": the pending CLI sign-in is dropped, and the page is the browser's own sign-in.
  const leaveCli = () => {
    takeCliLogin();
    setCli(null);
    navigate(ACCOUNT_ROUTES.signIn, { replace: true });
  };

  return <SignInForm cli={cli ?? undefined} onLeaveCli={cli ? leaveCli : undefined} />;
}
