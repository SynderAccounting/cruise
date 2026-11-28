import { useState } from "react";
import { Link } from "react-router-dom";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import type { Organization } from "./api";
import { useSetOrganizationQa } from "./hooks";

/**
 * Organization settings → Profile: whether the organization has QA — the phases Preparation, Testing and Test result after
 * Review, with the QA role, the QA settings and the QA agents. Off as an organization starts; its manager turns it on
 * here. A project of it follows, unless QA is switched off for that project on the Projects page. Turning it off is
 * refused while one of its tasks is being tested — the reason stays beside the switch.
 */
export function OrgQaSwitch({ organization }: { organization: Organization }) {
  const orgSlug = useOrgSlug();
  const enabled = organization.capabilities.qa;
  const [error, setError] = useState<string | null>(null);
  const set = useSetOrganizationQa();

  const toggle = () => {
    setError(null);
    set.mutate(!enabled, { onError: (err) => setError(apiErrorMessage(err, "Could not change QA.")) });
  };

  return (
    <section className="max-w-[720px] space-y-3 rounded-xl border border-gray-200 bg-surface p-6">
      <div className="flex items-center justify-between gap-4">
        <div className="min-w-0">
          <h3 className="text-base font-semibold text-gray-900">QA phases</h3>
          <p className="mt-0.5 text-sm text-gray-600">
            {enabled ? (
              <>
                Tasks go on to QA after Review — Preparation, Testing, Test result. A project follows the organization; switch QA off for one on{" "}
                <Link to={orgPath(orgSlug, "projects")} className="font-medium text-blue-700 hover:text-blue-900">
                  Projects
                </Link>
                .
              </>
            ) : (
              "Tasks end at Review, and no page shows a QA phase. Turn it on to give the organization's projects the QA phases, the QA role and the QA settings."
            )}
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={enabled}
          aria-label="The organization has the QA phases"
          disabled={set.isPending}
          onClick={toggle}
          className={cn("relative inline-flex h-5 w-9 shrink-0 items-center rounded-full transition-colors disabled:opacity-50", enabled ? "bg-blue-600" : "bg-gray-200")}
        >
          <span className={cn("inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform", enabled ? "translate-x-4.5" : "translate-x-1")} />
        </button>
      </div>
      {error && (
        <p role="alert" className="rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {error}
        </p>
      )}
    </section>
  );
}
