import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { SignInForm } from "@/features/account/SignInForm";
import { isValidPort, isValidState, saveCliLogin, type CliLogin } from "@/shared/cliLogin";

/**
 * Entry point of the Cruise CLI's browser sign-in: SignIn under a strip naming the CLI. It remembers where
 * the CLI listens first, so Continue with Google goes the way it always went — OAuth2CallbackPage hands the CLI its code —
 * and a password sign-in asks for a one-time code itself and hands it to the CLI's loopback.
 */
export function CliLoginPage() {
  const [searchParams] = useSearchParams();
  const [cli] = useState<CliLogin | null>(() => {
    const port = searchParams.get("port");
    const state = searchParams.get("state");
    if (!isValidPort(port) || !isValidState(state)) return null;
    saveCliLogin(port, state);
    return { port, state };
  });

  if (!cli) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-gray-50">
        <div className="bg-surface rounded-xl shadow-lg p-8 max-w-sm w-full text-center">
          <p className="text-red-700 font-medium mb-4">Invalid CLI login request</p>
          <a href="/login" className="text-blue-700 hover:underline text-sm">Back to login</a>
        </div>
      </div>
    );
  }

  return <SignInForm cli={cli} />;
}
