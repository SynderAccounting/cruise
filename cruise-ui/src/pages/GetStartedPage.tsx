import { Link, useLocation } from "react-router-dom";
import { ChecklistSteps } from "@/features/organization/checklistSteps";
import { checklistProgress, useChecklist } from "@/features/organization/checklist";
import { PROJECT_SECTION } from "@/features/settings/workspace/sections";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { projectPath } from "@/shared/routes";
import { PageSkeleton } from "@/shared/ui/Skeleton";

/** What the wizard hands over when its project step failed ("created but the project failed" state). */
interface ProjectProblemState {
  projectProblem?: string;
  organizationName?: string;
}

/**
 * The checklist (Checklist, `/org/get-started`): a manager's way to their first task, in any order. Guarded
 * like the other organization pages — the API answers anyone else 403, so a non-manager sees the same notice they would on
 * Members or Projects, not a redirect.
 */
export function GetStartedPage() {
  const orgSlug = useOrgSlug();
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const { data, isLoading, error, refetch } = useChecklist(manager);
  const progress = checklistProgress(data);
  const rawBanner = (useLocation().state as ProjectProblemState | null)?.projectProblem;
  // The server's sentence (a field problem, or its own fallback "something went wrong while making it") may
  // already end with a period; without trimming it, appending "Create it in step 4." doubles it.
  const banner = rawBanner?.trim().replace(/\.+$/, "");
  const bannerOrg = (useLocation().state as ProjectProblemState | null)?.organizationName;
  const projectKey = data?.steps.find((step) => step.id === "project")?.projectKey ?? null;

  if (!manager) {
    return <p className="text-sm text-gray-600">Only the organization's managers see this page.</p>;
  }
  if (isLoading) return <PageSkeleton />;
  if (error || !data) {
    return (
      <p className="rounded-xl border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">
        {apiErrorMessage(error, "Could not load the checklist.")}{" "}
        <button type="button" onClick={() => void refetch()} className="font-medium text-blue-700 hover:text-blue-900">
          retry
        </button>
      </p>
    );
  }

  return (
    <div className="max-w-3xl space-y-6">
      <div>
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <h2 className="text-2xl font-bold text-gray-900">Get started</h2>
          {progress && (
            <span className="text-sm font-medium text-gray-500">
              {progress.done} of {progress.total}
            </span>
          )}
        </div>
        <p className="mt-1 text-sm text-gray-600">Get {data.organizationName} ready for its first task — do the steps in any order.</p>
      </div>

      {banner && (
        <p role="status" className="rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-800">
          {bannerOrg ?? data.organizationName} is created, but its first project isn't: {banner}. Create it in step 4.
        </p>
      )}

      {!data.localSessions && (
        <p role="status" className="rounded-lg border border-blue-200 bg-blue-50 px-4 py-3 text-sm text-blue-800">
          Agent sessions run on your own runner until hosted runs open.{" "}
          {projectKey ? (
            <Link to={projectPath(orgSlug, projectKey, "settings", `section=${PROJECT_SECTION.agents}`)} className="font-medium underline hover:no-underline">
              Agents tab
            </Link>
          ) : (
            "Agents tab"
          )}
        </p>
      )}

      <ChecklistSteps checklist={data} />

      <p className="text-[13px] text-gray-500">
        When all is done, make a task with <strong className="font-medium text-gray-700">New task</strong> on the Delivery page. With Jira
        connected you can also put the label{" "}
        {data.syncLabel ? <code className="rounded bg-gray-100 px-1.5 py-0.5 font-mono text-gray-700">{data.syncLabel}</code> : "(not set)"} on an
        issue in your Jira project — Cruise picks it up at the next sync.
      </p>
    </div>
  );
}
