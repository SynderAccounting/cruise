import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import type { AuthResponse } from "@/shared/api/auth";
import { apiClient } from "@/shared/api/client";
import { finishSignIn } from "@/shared/api/me";
import { accountApi } from "@/features/account/api";
import { loopbackUrl, takeCliLogin } from "@/shared/cliLogin";
import { hasPendingInvitation } from "@/shared/invitationLink";
import { ACCOUNT_ROUTES } from "@/shared/routes";

export function OAuth2CallbackPage() {
  const [searchParams] = useSearchParams();
  const [error, setError] = useState<string | null>(null);
  const [handoff, setHandoff] = useState(false);
  // A code is good for one exchange, and StrictMode runs effects twice in development: once this page has sent it — to
  // the portal, or on to the CLI — a second run sends it nowhere, nor reports the refusal a second exchange would get.
  const sent = useRef(false);

  useEffect(() => {
    if (sent.current) return;
    const code = searchParams.get("code");
    const errorParam = searchParams.get("error");

    // The code is half of the proof: the other half is the cookie the sign-in left in this browser — the exchange sends it,
    // on a portal whose API is on another host too. A code opened in any other browser opens nothing.
    const exchange = (value: string) =>
      apiClient.post<AuthResponse>(`/api/auth/oauth2/exchange?code=${encodeURIComponent(value)}`, null, {
        withCredentials: true,
      });

    // A sign-in the Cruise CLI started. The browser's code is no use to the CLI — it opens only here — so the page
    // exchanges it, asks for a code made for the CLI with the tokens it got, hands that one to the CLI's loopback and
    // keeps no tokens in the browser.
    const cli = takeCliLogin();
    if (cli) {
      sent.current = true;
      setHandoff(true);
      const back = (params: Record<string, string>) => window.location.replace(loopbackUrl(cli.port, { ...params, state: cli.state }));
      if (!code) {
        back({ error: errorParam ?? "no_code" });
        return;
      }
      exchange(code)
        .then((res) => accountApi.cliCode(res.data.accessToken))
        .then((cliCode) => back({ code: cliCode }))
        .catch(() => back({ error: "sign_in_failed" }));
      return;
    }

    if (errorParam) {
      setError(errorParam === "no_email" ? "Google account has no email" : errorParam === "disabled" ? "Account is disabled" : errorParam);
      return;
    }

    if (!code) {
      setError("No authorization code received");
      return;
    }

    // An invitation saved while signing in takes the browser back to it instead of its usual landing page, which opens
    // afresh in place of this one.
    sent.current = true;
    exchange(code)
      .then((res) => finishSignIn(res.data, hasPendingInvitation() ? ACCOUNT_ROUTES.invite : "/", { replace: true }))
      .catch(() => {
        setError("Failed to exchange authorization code. It may have expired.");
      });
  }, [searchParams]);

  if (handoff) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-gray-50">
        <div className="text-center">
          <div className="w-8 h-8 border-2 border-blue-600 border-t-transparent rounded-full animate-spin mx-auto mb-3" />
          <p className="text-gray-500 text-sm">Returning to your terminal...</p>
        </div>
      </div>
    );
  }

  if (error) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-gray-50">
        <div className="bg-surface rounded-xl shadow-lg p-8 max-w-sm w-full text-center">
          <p className="text-red-700 font-medium mb-4">{error}</p>
          <a href="/login" className="text-blue-700 hover:underline text-sm">Back to login</a>
        </div>
      </div>
    );
  }

  return (
    <div className="min-h-screen flex items-center justify-center bg-gray-50">
      <div className="text-center">
        <div className="w-8 h-8 border-2 border-blue-600 border-t-transparent rounded-full animate-spin mx-auto mb-3" />
        <p className="text-gray-500 text-sm">Signing in with Google...</p>
      </div>
    </div>
  );
}
