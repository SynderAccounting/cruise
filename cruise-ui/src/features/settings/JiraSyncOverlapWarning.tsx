import { AlertTriangle } from "lucide-react";
import type { JiraSyncOverlap } from "./api";

/** One overlap in the owner's words: "QA-Automation syncs SD with label AI too: both projects would take the same issues". */
function sentence(overlap: JiraSyncOverlap): string {
  const what = overlap.syncLabel ? `${overlap.jiraProjectKey} with label ${overlap.syncLabel}` : `every ready ${overlap.jiraProjectKey} issue`;
  return `${overlap.projectName} syncs ${what} too: both projects would take the same issues.`;
}

/**
 * Over the project's Jira settings: the organization's other projects whose Jira sync takes this project's issues too —
 * each would make a task of every one. Nothing when there are none.
 */
export function JiraSyncOverlapWarning({ overlaps }: { overlaps: JiraSyncOverlap[] }) {
  if (overlaps.length === 0) return null;
  return (
    <div role="alert" className="mb-2 flex gap-2.5 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
      <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-700" aria-hidden="true" />
      <div className="space-y-1">
        {overlaps.map((overlap) => (
          <p key={overlap.projectKey}>{sentence(overlap)}</p>
        ))}
        <p className="text-[13px] text-amber-800">Give one of them another Jira project or sync label, or switch its Jira sync off.</p>
      </div>
    </div>
  );
}
