import { FlaskConical } from "lucide-react";
import { useQaStatus } from "../hooks";

/** The test server a QA phase runs on, as the QA app reports it — only where the Test Server connection is set up. */
export function QaEnvCard({ taskId }: { taskId: string }) {
  const { data: qa, isFetching, refetch } = useQaStatus(taskId, true);
  if (!qa?.configured) return null;
  const card = qa.taskCard;
  return (
    <section aria-label="QA environment" className="rounded-xl border border-border bg-surface p-4">
      <div className="mb-2 flex items-center justify-between">
        <h2 className="inline-flex items-center gap-1.5 text-[15px] font-semibold text-fg">
          <FlaskConical className="h-4 w-4 text-teal-700" aria-hidden="true" /> QA environment
        </h2>
        <button type="button" onClick={() => refetch()} disabled={isFetching} className="text-[13px] font-medium text-link hover:underline disabled:opacity-50">
          {isFetching ? "Refreshing…" : "Refresh"}
        </button>
      </div>
      {card ? (
        <div className="space-y-1 text-[13px] text-fg-2">
          <p>
            Test server <span className="font-semibold">#{card.number}</span>
            {card.status && <span className="ml-2 rounded bg-blue-50 px-1.5 py-0.5 text-xs text-blue-700">{card.status}</span>}
            {card.infraStatus && <span className="ml-1 rounded bg-gray-100 px-1.5 py-0.5 text-xs text-gray-600">{card.infraStatus}</span>}
          </p>
          {Object.entries(card.deployedRepos).map(([repo, branch]) => (
            <p key={repo} className="font-mono text-xs text-muted [overflow-wrap:anywhere]">
              {repo} → {branch}
            </p>
          ))}
          {card.failedDeployments.length > 0 && <p className="text-xs text-red-700">Failed deployments: {card.failedDeployments.join(", ")}</p>}
        </div>
      ) : (
        <p className="text-[13px] text-muted">
          Not deployed to any test server yet.
          {qa.availableNumbers.length > 0
            ? ` Free servers: ${qa.availableNumbers.map((n) => `#${n}`).join(", ")}.`
            : qa.queuedCount > 0
              ? ` Queue: ${qa.queuedCount} task(s) waiting.`
              : ""}
        </p>
      )}
    </section>
  );
}
