import { useState } from "react";
import { Archive } from "lucide-react";
import { useAuth } from "@/shared/hooks/useAuth";
import { DEMO_REFUSAL, DEMO_ROLE } from "@/shared/roles";
import { CloseOrganizationDialog } from "./CloseOrganizationDialog";

/**
 * Organization settings → Danger zone: Close organization, any of its managers', whatever number of projects it has. A demo
 * account sees the button inert, with why.
 */
export function OrgDangerZoneTab({ organization }: { organization: { id: string; name: string } }) {
  const demo = useAuth((s) => s.hasRole(DEMO_ROLE));
  const [closing, setClosing] = useState(false);

  return (
    <section aria-labelledby="org-danger-close" className="bg-surface border border-red-200 rounded-xl p-6 max-w-[720px]">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0 flex-[1_1_20rem]">
          <h3 id="org-danger-close" className="text-base font-semibold text-gray-900">
            Close organization
          </h3>
          <p className="mt-0.5 text-sm text-gray-600">
            Everyone loses access to {organization.name} at once, its projects are archived and it never opens again. The Cruise
            admins may then delete it with all it holds.
          </p>
          {demo && <p className="mt-2 text-sm text-gray-600">{DEMO_REFUSAL}</p>}
        </div>
        <button
          type="button"
          onClick={() => setClosing(true)}
          disabled={demo}
          aria-describedby="org-danger-close"
          className="inline-flex items-center gap-2 h-9 px-3.5 rounded-lg border border-red-300 bg-surface text-sm font-medium text-red-700 hover:bg-red-50 disabled:opacity-50 disabled:cursor-not-allowed"
        >
          <Archive className="w-4 h-4" aria-hidden="true" />
          Close organization…
        </button>
      </div>
      {closing && <CloseOrganizationDialog organization={organization} onClose={() => setClosing(false)} />}
    </section>
  );
}
