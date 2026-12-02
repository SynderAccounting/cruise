import { useState } from "react";
import { Link } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { useOrganization } from "@/features/organization/hooks";
import { ORG_SECTION } from "@/features/settings/workspace/sections";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { currentProject, useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import { useUpdateProject } from "./hooks";

/**
 * Project settings → QA: whether this project has the QA phases. A project follows its organization from the day it is
 * made, and the setting can be changed here, in the project: off, its tasks end at Review and no page of it shows a QA
 * phase; on again, it follows the organization. Where the organization has no QA there is nothing to switch — the page
 * says where its manager turns it on. Switching it off is refused while a task of the project is being tested; the reason
 * stays under the switch.
 */
export function ProjectQaSwitch() {
  const orgSlug = useOrgSlug();
  const queryClient = useQueryClient();
  const project = useAuth(currentProject);
  // The switch is the organization's project list's: its managers change it, a project manager sees where it stands.
  const orgManager = useAuth((s) => s.hasRole("MANAGER"));
  const organizationQa = useOrganization().data?.capabilities.qa;
  const update = useUpdateProject();
  const [error, setError] = useState<string | null>(null);
  if (!project || organizationQa === undefined) return null;
  // The project's own switch is what the person's project says wherever the organization has QA.
  const on = organizationQa && project.qa !== false;

  const toggle = () => {
    setError(null);
    update.mutate(
      { id: project.id, change: { qa: !on } },
      {
        // The QA settings of the page come and go with the switch, and so do the stages of the task card.
        onSuccess: () => {
          void queryClient.invalidateQueries({ queryKey: ["settings"] });
          void queryClient.invalidateQueries({ queryKey: ["delivery", "phase-groups"] });
        },
        onError: (err) => setError(apiErrorMessage(err, "Could not change QA.")),
      },
    );
  };

  return (
    <section className="max-w-[720px] space-y-3 rounded-xl border border-gray-200 bg-surface p-5">
      <div className="flex items-center justify-between gap-4">
        <div className="min-w-0">
          <h3 className="text-base font-semibold text-gray-900">QA phases</h3>
          <p className="mt-0.5 text-sm text-gray-600">
            {!organizationQa ? (
              <>
                The organization has no QA, so this project has none: every task ends at Review. Its manager turns it on under{" "}
                {orgManager ? (
                  <Link to={orgPath(orgSlug, "settings", `section=${ORG_SECTION.profile}`)} className="font-medium text-blue-700 hover:text-blue-900">
                    Organization settings → Profile
                  </Link>
                ) : (
                  "Organization settings → Profile"
                )}
                .
              </>
            ) : on ? (
              `${project.name} follows the organization: its tasks go on to QA after Review — Preparation, Testing, Test result.`
            ) : (
              `QA is off for ${project.name}: its tasks end at Review, and no page of it shows a QA phase. Turn it on to follow the organization again.`
            )}
          </p>
          {organizationQa && !orgManager && <p className="mt-1 text-[13px] text-gray-500">Changed by an organization manager.</p>}
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={on}
          aria-label={`${project.name} has the QA phases`}
          disabled={!organizationQa || !orgManager || update.isPending}
          onClick={toggle}
          className={cn("relative inline-flex h-5 w-9 shrink-0 items-center rounded-full transition-colors disabled:opacity-50", on ? "bg-blue-600" : "bg-gray-200")}
        >
          <span className={cn("inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform", on ? "translate-x-4.5" : "translate-x-1")} />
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
