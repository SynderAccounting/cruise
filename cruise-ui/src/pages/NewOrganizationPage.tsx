import { useEffect, useRef } from "react";
import { Navigate } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { NewOrganizationWizard } from "@/features/onboarding/NewOrganizationWizard";
import { authApi } from "@/shared/api/auth";
import { readMe } from "@/shared/api/me";
import { useAuth } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { ACCOUNT_ROUTES } from "@/shared/routes";
import { PageSkeleton } from "@/shared/ui/Skeleton";

type Verdict = "org" | "welcome" | "wizard";

/**
 * `/organizations/new` (members too): the wizard for a person the server says may create an
 * organization (`canCreateOrganization`) — a member whatever the sign-up mode, while they have made fewer than the
 * platform allows. A member who may not goes back to their project, told why. A person in no organization comes in as
 * before: with sign-up mode OPEN (`onboarding === "CREATE_ORGANIZATION"`), or invited (`INVITED`) while sign-up is OPEN
 * too — an invitation does not take the wizard away from someone who would rather start their own organization. Anyone
 * else waiting for something else (an unverified address, an invite-only or closed Cruise) goes to `/welcome`, which
 * already says what they are waiting for.
 *
 * The verdict is decided once, on the first fresh `/me` (and, for `INVITED`, the first `auth/options`), and frozen in
 * a ref: the wizard's own `create()` calls `readMe()` after `POST /api/organizations` succeeds, which puts the new
 * organization on `user` while the wizard is still showing its last (optional) step. Re-reading the store on that
 * update would see the new membership and navigate this person away before the wizard's own `setStep(3)` runs — the
 * step and the Skip → checklist hand-off would never be reached.
 */
export function NewOrganizationPage() {
  const user = useAuth((s) => (s.userFresh ? s.user : null));
  const verdict = useRef<Verdict | null>(null);
  const { data: options } = useQuery({ queryKey: ["auth-options"], queryFn: authApi.options, staleTime: 300_000, retry: false });

  useEffect(() => {
    if (!user) void readMe();
  }, [user]);

  if (verdict.current === null) {
    if (!user) return <PageSkeleton />;
    if (user.canCreateOrganization) {
      verdict.current = "wizard";
    } else if ((user.organizations ?? []).length > 0) {
      verdict.current = "org";
    } else if (user.onboarding === "CREATE_ORGANIZATION") {
      verdict.current = "wizard";
    } else if (user.onboarding === "INVITED") {
      if (!options) return <PageSkeleton />;
      verdict.current = (user.canCreateOrganization ?? options.signupMode === "OPEN") ? "wizard" : "welcome";
    } else {
      verdict.current = "welcome";
    }
  }

  if (verdict.current === "org") return <RefusedToMember />;
  if (verdict.current === "welcome") return <Navigate to={ACCOUNT_ROUTES.welcome} replace />;
  return <NewOrganizationWizard />;
}

/** A member the server does not let create another organization: back to their project, with the reasons it may be. */
function RefusedToMember() {
  const told = useRef(false);
  useEffect(() => {
    if (told.current) return;
    told.current = true;
    useToast.getState().add({
      type: "warning",
      title: "You can't create an organization now",
      message: "You have made as many organizations as you may, or your email address is not confirmed yet.",
    });
  }, []);
  return <Navigate to="/" replace />;
}
