import { useEffect, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { apiClient } from "@/shared/api/client";
import type { UserResponse } from "@/shared/api/auth";
import { useAuth } from "@/shared/hooks/useAuth";
import { accountApi } from "@/features/account/api";
import { loopbackUrl, takeCliLogin } from "@/shared/cliLogin";
import { hasPendingInvitation } from "@/shared/invitationLink";
import { ACCOUNT_ROUTES } from "@/shared/routes";

export function OAuth2CallbackPage() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const { setTokens, setUser } = useAuth();
  const [error, setError] = useState<string | null>(null);
  const [handoff, setHandoff] = useState(false);
  // StrictMode runs effects twice in development; once the code went to the CLI, nothing else may touch it.
  const handedOff = useRef(false);

  useEffect(() => {
    if (handedOff.current) return;
    const code = searchParams.get("code");
    const errorParam = searchParams.get("error");

    // The code is half of the proof: the other half is the cookie the sign-in left in this browser — the exchange sends it,
    // on a portal whose API is on another host too. A code opened in any other browser opens nothing.
    const exchange = (value: string) =>
      apiClient.post<{ accessToken: string; refreshToken: string }>(`/api/auth/oauth2/exchange?code=${encodeURIComponent(value)}`, null, {
        withCredentials: true,
      });

    // A sign-in the Cruise CLI started. The browser's code is no use to the CLI — it opens only here — so the page
    // exchanges it, asks for a code made for the CLI with the tokens it got, hands that one to the CLI's loopback and
    // keeps no tokens in the browser.
    const cli = takeCliLogin();
    if (cli) {
      handedOff.current = true;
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

    exchange(code)
      .then(async (res) => {
        setTokens(res.data.accessToken, res.data.refreshToken);
        const me = await apiClient.get<UserResponse>("/api/auth/me");
        setUser(me.data);
        // An invitation saved while signing in takes the browser back to it instead of its usual landing page.
        const target = hasPendingInvitation() ? ACCOUNT_ROUTES.invite : "/";
        window.history.replaceState({}, "", target);
        navigate(target);
      })
      .catch(() => {
        setError("Failed to exchange authorization code. It may have expired.");
      });
  }, [searchParams, navigate, setTokens, setUser]);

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
