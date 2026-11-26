import { Fragment } from "react";
import { Link } from "react-router-dom";
import type { MembershipSummary } from "@/shared/api/auth";
import { orgHomePath } from "@/shared/routes";
import { NOT_ACTIVE_HINT, notActiveTitle } from "./status";

/** "Open Acme or Anya Lab." — links to [organizations]; nothing when there are none. */
export function OpenOrganizations({ organizations, lead = "Open" }: { organizations: MembershipSummary[]; lead?: string }) {
  if (organizations.length === 0) return null;
  return (
    <p className="mt-4 text-sm text-gray-700">
      {lead}{" "}
      {organizations.map((organization, at) => (
        <Fragment key={organization.id}>
          {at > 0 && (at === organizations.length - 1 ? " or " : ", ")}
          <Link to={orgHomePath(organization.slug)} className="font-medium text-blue-700 hover:text-blue-900">
            {organization.name}
          </Link>
        </Fragment>
      ))}
      .
    </p>
  );
}

/**
 * An organization of the person's whose pages do not open — suspended, say: what it is and who to ask, beside the
 * sidebar, with the way to their other organizations that are active.
 */
export function OrganizationNotActive({ organization, others }: { organization: MembershipSummary; others: MembershipSummary[] }) {
  return (
    <div className="max-w-xl py-12">
      <h2 className="text-xl font-semibold text-gray-900">{notActiveTitle(organization)}</h2>
      <p className="mt-2 text-sm text-gray-600">{NOT_ACTIVE_HINT}</p>
      <OpenOrganizations organizations={others} lead="Meanwhile, open" />
    </div>
  );
}
