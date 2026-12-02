import { Link } from "react-router-dom";
import { AlertTriangle, Loader2 } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { currentProject, useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath, projectPath } from "@/shared/routes";
import { CONNECTION_SECTION } from "@/features/settings/workspace/sections";
import { useResumeClaude } from "@/features/organization/hooks";
import { useDeliveryConfig } from "./hooks";

/** When a pause began or ends: its time on the same day, its day and time on another. */
function moment(iso: string): string {
  const at = new Date(iso);
  const time = at.toLocaleTimeString("en-US", { hour: "2-digit", minute: "2-digit", hour12: false });
  if (at.toDateString() === new Date().toDateString()) return time;
  return `${at.toLocaleDateString("en-US", { month: "short", day: "numeric" })}, ${time}`;
}

/** Why the queue is paused, by the pause's kind: a subscription's usage limit or refused token, or what befell an API key. */
function pausedBecause(kind: string | null | undefined): string {
  switch (kind) {
    case "CREDIT":
      return "Claude's API key ran out of credit";
    case "INVALID_KEY":
      return "Claude's API key was refused as invalid";
    case "RATE_LIMIT":
      return "Claude's API key hit its rate limit, or the API was overloaded";
    case "INVALID_TOKEN":
      return "Claude's subscription token was refused as invalid";
    default:
      return "Claude's usage limit was reached";
  }
}

/**
 * The open project's Claude credential, when something is wrong with it: its subscription's usage limit was
 * reached or its token refused — or, for a project on an API key, the key ran out of credit, was refused or hit
 * its rate limit — and the queue is paused until the pause ends by itself, or a manager resumes it or replaces the token or
 * the key; or the credential its method needs is not set at all, and no Claude session can start — said only while the
 * project has no other engine connected: with Codex or Gemini set up its work has an engine to run on, and a phase still
 * given to Claude says what it lacks when it is started. On the Delivery list, a task's card and the Dashboard; nothing
 * while all is well.
 */
export function ClaudePauseBanner() {
  const orgSlug = useOrgSlug();
  const { data } = useDeliveryConfig();
  const status = data?.claudeSubscription;
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const project = useAuth(currentProject);
  const resume = useResumeClaude();
  const missing = status?.missing === true && !status.anotherEngineConnected;
  if (!status || (!status.paused && !missing)) return null;
  const name = project?.name ?? "This project";
  const enginesPage = orgPath(orgSlug, "settings", `section=${CONNECTION_SECTION.engines}`);
  const onKey = status.method === "API_KEY";
  // The project's own token or key is replaced on its settings' AI Engine API; the organization's on the organization's.
  const projectSettings = project ? projectPath(orgSlug, project.key, "settings", `section=${CONNECTION_SECTION.engines}`) : null;
  const replaceAt = status.source === "PROJECT" && projectSettings ? projectSettings : enginesPage;

  if (!status.paused) {
    return (
      <div role="status" className="mb-4 flex flex-wrap items-center gap-3 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
        <AlertTriangle className="w-4 h-4 shrink-0 text-amber-700" aria-hidden="true" />
        <span className="flex-1">
          {onKey ? "No Claude API key" : "No Claude subscription"} — {name}'s Claude sessions cannot start.
        </span>
        {manager ? (
          <span className="text-amber-800">
            <Link to={enginesPage} className="font-medium text-amber-900 underline">
              Set it in Organization settings → Connections → AI Engine API
            </Link>
            {projectSettings && (
              <>
                , or the project's own in{" "}
                <Link to={projectSettings} className="font-medium text-amber-900 underline">
                  its settings
                </Link>
              </>
            )}
          </span>
        ) : (
          <span className="text-amber-800">A manager can set it.</span>
        )}
      </div>
    );
  }
  return (
    <div role="status" className="mb-4 flex flex-wrap items-center gap-3 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
      <AlertTriangle className="w-4 h-4 shrink-0 text-amber-700" aria-hidden="true" />
      <span className="flex-1">
        {pausedBecause(status.kind)}
        {status.pausedAt ? ` at ${moment(status.pausedAt)}` : ""} — {name}'s queue is paused.
        <span className="block text-amber-800">
          {status.resumeAt
            ? `Paused — resumes by itself at ${moment(status.resumeAt)}${manager ? ", or Resume now" : ""}.`
            : status.kind === "INVALID_KEY"
              ? "Paused until a manager replaces the key or resumes it."
              : status.kind === "INVALID_TOKEN"
                ? "Paused until a manager replaces the token or resumes it."
                : "Paused until a manager resumes it."}
        </span>
      </span>
      {manager && (
        <span className="flex items-center gap-3">
          <button
            type="button"
            disabled={resume.isPending}
            onClick={() => resume.mutate(project?.id)}
            className="inline-flex items-center gap-2 h-8 px-3 rounded-lg bg-amber-600 text-sm font-medium text-white hover:bg-amber-700 dark:hover:bg-amber-500 disabled:opacity-50"
          >
            {resume.isPending && <Loader2 className="w-4 h-4 animate-spin" aria-hidden="true" />}
            Resume
          </button>
          <Link to={replaceAt} className="font-medium text-amber-900 underline">
            {onKey ? "Replace key" : "Replace token"}
          </Link>
        </span>
      )}
      {resume.error && <span className="basis-full text-red-700">{apiErrorMessage(resume.error, "Could not resume the subscription.")}</span>}
    </div>
  );
}
