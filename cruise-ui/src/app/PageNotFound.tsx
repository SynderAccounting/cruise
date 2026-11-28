import { Link, useLocation } from "react-router-dom";
import { homeMembership, lastProjectIn } from "@/features/projects/projects";
import { useAuth, useCurrentMembership } from "@/shared/hooks/useAuth";
import { projectPath } from "@/shared/routes";

/**
 * An address that names no page of the portal's: says so, beside the sidebar, and links the person's last project — in
 * the organization the address names, else in their last one.
 */
export function PageNotFound() {
  const { pathname } = useLocation();
  const user = useAuth((s) => s.user);
  const membership = useCurrentMembership() ?? homeMembership(user) ?? undefined;
  const last = lastProjectIn(membership, user);
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">Page not found</h2>
      <p className="mt-2 text-sm text-gray-600">
        Cruise has no page at <span className="font-mono">{pathname}</span>.
      </p>
      {membership && last && (
        <p className="mt-4 text-sm text-gray-700">
          Open{" "}
          <Link to={projectPath(membership.slug, last.key)} className="font-medium text-blue-700 hover:text-blue-900">
            {last.name}
          </Link>
          , your last project.
        </p>
      )}
    </div>
  );
}
