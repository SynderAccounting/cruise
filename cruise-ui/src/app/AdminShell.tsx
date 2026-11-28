import { Suspense, useEffect } from "react";
import { Link, Navigate, Outlet, useNavigate } from "react-router-dom";
import { ArrowLeft, Building2, ScrollText, SlidersHorizontal, Users } from "lucide-react";
import { useQueryClient } from "@tanstack/react-query";
import { readMe, stopReadingMe } from "@/shared/api/me";
import { CHECKLIST_KEY } from "@/features/organization/checklist";
import { useAuth } from "@/shared/hooks/useAuth";
import { ADMIN_ROUTES } from "@/shared/routes";
import { ThemeSwitcher } from "@/shared/theme/ThemeSwitcher";
import { PageSkeleton } from "@/shared/ui/Skeleton";
import { ToastContainer } from "@/shared/ui/ToastContainer";
import { usePlatformSettingsCommands } from "@/features/settings/workspace/useSettingsCommands";
import { AppShell, type ShellNavGroup } from "./shell/AppShell";

const GROUPS: ShellNavGroup[] = [
  {
    items: [
      { to: ADMIN_ROUTES.organizations, label: "Organizations", icon: Building2 },
      { to: ADMIN_ROUTES.people, label: "People", icon: Users },
      { to: ADMIN_ROUTES.settings, label: "Platform settings", icon: SlidersHorizontal },
      { to: ADMIN_ROUTES.audit, label: "Platform audit", icon: ScrollText },
    ],
  },
];

/**
 * The platform admin's own shell : "Platform admin" with four sections — Organizations, People,
 * Platform settings, Platform audit — "Back to Cruise", the ADMIN's name, Sign out and the theme; the same frame as the
 * app's (sidebar, icon rail or top bar by width).
 *
 * The role check waits for a *fresh* read of the person rather than `ProtectedRoute`'s immediate one: a deep link opened
 * before this tab has ever read `/api/auth/me` would otherwise bounce an actual ADMIN home on the stale (empty) persisted
 * copy. Once fresh, anyone without the role is sent to `/`, same as `ProtectedRoute` would.
 */
export function AdminShell() {
  const user = useAuth((s) => (s.userFresh ? s.user : null));
  const isAdmin = useAuth((s) => s.hasRole("ADMIN"));
  const logout = useAuth((s) => s.logout);
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  // On Platform settings the search finds the server's settings too.
  const platformCommands = usePlatformSettingsCommands();

  useEffect(() => {
    void readMe();
    return stopReadingMe;
  }, []);

  if (!user) return <PageSkeleton />;
  if (!isAdmin) return <Navigate to="/" replace />;
  const name = [user.firstName, user.lastName].filter(Boolean).join(" ") || user.email;

  const signOut = () => {
    queryClient.removeQueries({ queryKey: CHECKLIST_KEY });
    logout();
    navigate("/login");
  };

  return (
    <AppShell
      groups={GROUPS}
      title="Platform admin"
      commands={platformCommands ? [platformCommands] : undefined}
      header={<div className="px-2 text-sm font-semibold text-gray-500">Platform admin</div>}
      // The admin pages say why a change was refused in a toast, as the rest of the portal does: without this they said nothing.
      overlays={<ToastContainer />}
      footer={
        <>
          <Link to="/" className="mb-3 inline-flex items-center gap-1.5 text-sm font-medium text-gray-700 hover:text-gray-900">
            <ArrowLeft className="h-4 w-4" aria-hidden="true" />
            Back to Cruise
          </Link>
          <div className="truncate text-sm font-medium text-gray-700">{name}</div>
          <button type="button" onClick={signOut} className="mt-1 text-xs text-gray-500 hover:text-red-700 transition-colors">
            Sign out
          </button>
          <ThemeSwitcher className="mt-3" />
        </>
      }
    >
      <div className="mx-auto max-w-6xl">
        {/* The sidebar stays while a page's code downloads. */}
        <Suspense fallback={<PageSkeleton />}>
          <Outlet />
        </Suspense>
      </div>
    </AppShell>
  );
}
