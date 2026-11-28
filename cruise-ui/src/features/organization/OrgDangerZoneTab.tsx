import { Archive } from "lucide-react";

/**
 * Organization settings → Danger zone: what would end the organization's work. Archiving an organization
 * is the platform's, not a manager's, in this release — the button says so and does nothing.
 */
export function OrgDangerZoneTab({ organization }: { organization: string }) {
  return (
    <section aria-labelledby="org-danger-archive" className="bg-surface border border-red-200 rounded-xl p-6 max-w-[720px]">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h3 id="org-danger-archive" className="text-base font-semibold text-gray-900">
            Archive organization
          </h3>
          <p className="mt-0.5 text-sm text-gray-600">
            Stops every project of {organization} and keeps everything. Contact Cruise admins to archive an organization.
          </p>
        </div>
        <button
          type="button"
          disabled
          aria-describedby="org-danger-archive"
          className="inline-flex items-center gap-2 h-9 px-3.5 rounded-lg border border-red-300 bg-surface text-sm font-medium text-red-700 opacity-50 cursor-not-allowed"
        >
          <Archive className="w-4 h-4" aria-hidden="true" />
          Archive organization
        </button>
      </div>
    </section>
  );
}
