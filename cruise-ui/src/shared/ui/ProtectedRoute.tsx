import { Navigate } from "react-router-dom";
import { useAuth } from "@/shared/hooks/useAuth";

interface ProtectedRouteProps {
  children: React.ReactNode;
}

export function ProtectedRoute({ children }: ProtectedRouteProps) {
  const { isAuthenticated, hasLiveSession, logout } = useAuth();

  if (!isAuthenticated()) {
    return <Navigate to="/login" replace />;
  }

  // Both access and refresh tokens expired — session can't recover without re-login.
  // Clear stale tokens and send to login with an expired flag so the page can show a notice.
  if (!hasLiveSession()) {
    logout();
    return <Navigate to="/login?expired=1" replace />;
  }

  return <>{children}</>;
}
