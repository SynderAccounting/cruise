import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { apiClient } from "@/shared/api/client";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath } from "@/shared/routes";

interface WebhookEvent {
  event: string;
  action: string | null;
  repository: string | null;
  receivedAt: string;
}

interface WebhookStatus {
  configured: boolean;
  /** The organization connected an installation of the app: only then do its deliveries reach this project. */
  connected: boolean;
  lastEvent: WebhookEvent | null;
  lastReceivedAt: string | null;
}

function when(iso: string): string {
  return new Date(iso).toLocaleString(undefined, { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });
}

/**
 * Under a project's GitHub Issues settings: whether the portal takes the Cruise GitHub App's webhook, whether
 * the organization connected the app, and what GitHub last told this project through the organization's installations —
 * so a manager sees that Instant updates from GitHub really arrive.
 */
export function GitHubWebhookPanel() {
  const orgSlug = useOrgSlug();
  const orgManager = useAuth((s) => s.hasRole("MANAGER"));
  const { data, isLoading, error } = useQuery({
    queryKey: ["github-webhook-status"],
    queryFn: () => apiClient.get<WebhookStatus>("/api/github/webhook/status").then((r) => r.data),
    refetchInterval: 30_000,
  });

  return (
    <div className="rounded-lg border border-gray-200 bg-gray-50/60 p-4">
      <div className="text-sm font-medium text-gray-800">GitHub App webhook</div>
      {isLoading ? (
        <p className="mt-1 text-[13px] text-gray-600">Checking…</p>
      ) : error || !data ? (
        <p className="mt-1 text-[13px] text-gray-600">The webhook's state could not be read.</p>
      ) : !data.configured ? (
        <p className="mt-1 text-[13px] text-amber-800">
          Not set up on this portal: a platform administrator sets up the GitHub App's webhook in Platform settings →
          Integrations. Until then, issues come in with the regular sync.
        </p>
      ) : !data.connected ? (
        <p className="mt-1 text-[13px] text-amber-800">
          The organization has not connected the Cruise GitHub App, so GitHub&apos;s events don&apos;t reach this project yet:{" "}
          {orgManager ? (
            <Link to={orgPath(orgSlug, "settings", "tab=c-github")} className="font-medium underline">
              connect it in Organization settings → GitHub
            </Link>
          ) : (
            "an organization manager connects it in Organization settings → GitHub"
          )}
          . Until then, issues come in with the regular sync.
        </p>
      ) : (
        <div className="mt-1 flex flex-col gap-2 text-[13px] text-gray-700">
          {data.lastEvent ? (
            <p>
              Last event for this project's repositories: <b className="font-medium text-gray-900">{data.lastEvent.event}</b>
              {data.lastEvent.action && ` · ${data.lastEvent.action}`}
              {data.lastEvent.repository && ` · ${data.lastEvent.repository}`} — {when(data.lastEvent.receivedAt)}.
            </p>
          ) : data.lastReceivedAt ? (
            <p>
              Nothing yet for this project's repositories. GitHub last reached the organization on {when(data.lastReceivedAt)}:
              check that the app is installed on these repositories and sends the Issues event.
            </p>
          ) : (
            <p>
              GitHub has not sent the organization anything yet: an event appears here once an issue of these repositories
              changes.
            </p>
          )}
        </div>
      )}
    </div>
  );
}
