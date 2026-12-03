import { useEffect } from "react";
import { Navigate } from "react-router-dom";
import { isLeaving, SESSION_EXPIRED, signOut } from "@/shared/accountChange";
import { useAuth } from "@/shared/hooks/useAuth";
import { ACCOUNT_ROUTES } from "@/shared/routes";

interface ProtectedRouteProps {
  children: React.ReactNode;
}

export function ProtectedRoute({ children }: ProtectedRouteProps) {
  const signedIn = useAuth((s) => s.isAuthenticated());
  const live = useAuth((s) => s.hasLiveSession());
  // Both access and refresh tokens expired — the session can't recover without a sign-in.
  const expired = signedIn && !live;

  // Signing out changes the stores and asks the server, which a render must not do: it happens once this one is done, and
  // the sign-in page opens afresh, saying the session expired.
  useEffect(() => {
    if (expired) signOut(SESSION_EXPIRED);
  }, [expired]);

  // On its way to a fresh page — a sign-out — the page sends nobody anywhere: that would race the page it opens.
  if (isLeaving() || expired) return null;
  if (!signedIn) return <Navigate to={ACCOUNT_ROUTES.signIn} replace />;
  return <>{children}</>;
}
