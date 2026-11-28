import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle, ExternalLink, Loader2, XCircle } from "lucide-react";
import { apiClient } from "@/shared/api/client";
import { apiErrorMessage } from "@/shared/api/errorMessage";

/** Organization settings → GitHub → the GitHub App: the installations whose webhook reaches this organization. */
export interface GitHubAppInstallation {
  installationId: number;
  account: string;
  accountType: string | null;
  connectedBy: string | null;
  connectedAt: string;
}

export interface GitHubAppStatus {
  /** Whether this server can offer the GitHub App: its app and webhook are set up. */
  available: boolean;
  installUrl: string | null;
  installations: GitHubAppInstallation[];
}

interface GitHubAppConnected {
  status: GitHubAppStatus;
  connected: string[];
  elsewhere: string[];
  skipped: string[];
}

const BASE = "/api/org/github-app";
const STATUS_KEY = ["github-app"] as const;

const gitHubAppApi = {
  get: () => apiClient.get<GitHubAppStatus>(BASE).then((r) => r.data),
  start: () => apiClient.post<{ authorizeUrl: string }>(`${BASE}/start`).then((r) => r.data),
  complete: (state: string, code: string) =>
    apiClient.post<GitHubAppConnected>(`${BASE}/complete`, { state, code }).then((r) => r.data),
  disconnect: (installationId: number) =>
    apiClient.delete<GitHubAppStatus>(`${BASE}/installations/${installationId}`).then((r) => r.data),
};

/** After a connect or a disconnect: this panel and the projects' webhook panels read again. */
function useGitHubAppChanged() {
  const qc = useQueryClient();
  return (status: GitHubAppStatus) => {
    qc.setQueryData(STATUS_KEY, status);
    qc.invalidateQueries({ queryKey: ["github-webhook-status"] });
  };
}

const button =
  "inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium rounded-lg disabled:opacity-50 transition-colors whitespace-nowrap";

/**
 * The GitHub App on the GitHub card: GitHub sends the app's webhook for every installation, and a delivery reaches this
 * organization's projects only from an installation connected here. Connect sends the manager to GitHub to authorize the
 * app; on return, each installation their GitHub account reaches on a project's GitHub organization is connected. A server
 * without the app shows nothing.
 */
export function GitHubAppPanel() {
  const { data: status } = useQuery({ queryKey: STATUS_KEY, queryFn: gitHubAppApi.get });
  const changed = useGitHubAppChanged();
  const [confirming, setConfirming] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const start = useMutation({
    mutationFn: gitHubAppApi.start,
    onSuccess: ({ authorizeUrl }) => window.location.assign(authorizeUrl),
    onError: (err) => setError(apiErrorMessage(err, "Could not start connecting the GitHub App.")),
  });
  const disconnect = useMutation({
    mutationFn: gitHubAppApi.disconnect,
    onSuccess: (next) => {
      setConfirming(null);
      changed(next);
    },
    onError: (err) => setError(apiErrorMessage(err, "Could not disconnect the installation.")),
  });
  if (!status?.available) return null;

  const busy = start.isPending || disconnect.isPending;
  const connected = status.installations.length > 0;
  return (
    <div className="mt-4 rounded-lg border border-gray-200 bg-gray-50 p-3.5">
      <div className="flex flex-wrap items-center gap-3">
        <div className="min-w-[220px] flex-1 text-[13px] text-gray-700">
          {connected ? (
            <p>
              <span className="font-medium text-gray-900">GitHub App connected.</span> Issues of these accounts reach the
              organization&apos;s projects within seconds, in projects that switch on Instant updates from GitHub.
            </p>
          ) : (
            <p>
              <span className="font-medium text-gray-900">Connect the Cruise GitHub App</span> so issues reach your projects
              within seconds: install it on your GitHub organization, then connect it here with your GitHub account. Each
              installation your account reaches on a project&apos;s GitHub organization is connected.
            </p>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {status.installUrl && (
            <a
              href={status.installUrl}
              target="_blank"
              rel="noreferrer"
              className={`${button} text-gray-700 bg-surface border border-gray-300 hover:bg-gray-50`}
            >
              Install on GitHub
              <ExternalLink className="w-3.5 h-3.5" aria-hidden="true" />
            </a>
          )}
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              setError(null);
              start.mutate();
            }}
            className={`${button} text-white bg-blue-600 hover:bg-blue-700 dark:hover:bg-blue-500`}
          >
            {start.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
            {connected ? "Connect again" : "Connect GitHub App"}
          </button>
        </div>
      </div>
      {connected && (
        <ul className="mt-3 divide-y divide-gray-200 rounded-lg border border-gray-200 bg-surface">
          {status.installations.map((installation) => (
            <li key={installation.installationId} className="flex flex-wrap items-center gap-x-3 gap-y-2 px-3 py-2 text-[13px]">
              <div className="min-w-0 flex-1">
                <span className="font-medium text-gray-900 [overflow-wrap:anywhere]">{installation.account}</span>
                {installation.accountType && <span className="text-gray-500"> · {installation.accountType}</span>}
                <div className="text-gray-500">
                  {installation.connectedBy && `By ${installation.connectedBy} `}
                  on {new Date(installation.connectedAt).toLocaleDateString()}
                </div>
              </div>
              {confirming === installation.installationId ? (
                <div className="flex flex-wrap items-center gap-2">
                  <span className="text-gray-700">Disconnect? Its issues come in with the regular sync only.</span>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => disconnect.mutate(installation.installationId)}
                    className={`${button} text-white bg-red-700 hover:bg-red-800 dark:bg-red-600 dark:hover:bg-red-500`}
                  >
                    {disconnect.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                    Disconnect
                  </button>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => setConfirming(null)}
                    className={`${button} text-gray-700 bg-surface border border-gray-300 hover:bg-gray-50`}
                  >
                    Cancel
                  </button>
                </div>
              ) : (
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => {
                    setError(null);
                    setConfirming(installation.installationId);
                  }}
                  aria-label={`Disconnect ${installation.account}`}
                  className={`${button} text-gray-700 bg-surface border border-gray-300 hover:bg-gray-50`}
                >
                  Disconnect
                </button>
              )}
            </li>
          ))}
        </ul>
      )}
      {error && <p className="mt-2 text-[13px] text-red-700">{error}</p>}
    </div>
  );
}

/** What a completed connection did, in a sentence or three. */
function outcomeOf(result: GitHubAppConnected): { ok: boolean; message: string } {
  const parts: string[] = [];
  if (result.connected.length > 0) parts.push(`The GitHub App is connected for ${result.connected.join(", ")}.`);
  if (result.elsewhere.length > 0) {
    parts.push(`Already connected to another Cruise organization: ${result.elsewhere.join(", ")}. Ask a platform administrator if it is yours.`);
  }
  if (result.skipped.length > 0) {
    parts.push(`Not connected: ${result.skipped.join(", ")} — no project of the organization uses it as its GitHub organization.`);
  }
  if (parts.length === 0) {
    parts.push("Your GitHub account reaches no installation of the Cruise GitHub App: install it on your GitHub organization first.");
  }
  return { ok: result.connected.length > 0, message: parts.join(" ") };
}

/**
 * GitHub's return to Organization settings (`?github-app-state=…&github-app-code=…`, or `&github-app-error=…`): the
 * connection is completed once, as the signed-in manager, the address is cleaned, and the outcome stays on the page until
 * dismissed.
 */
export function GitHubAppConnectReturn() {
  const [params, setParams] = useSearchParams();
  const changed = useGitHubAppChanged();
  const taken = useRef(false);
  const [pending, setPending] = useState(false);
  const [outcome, setOutcome] = useState<{ ok: boolean; message: string } | null>(null);

  useEffect(() => {
    const state = params.get("github-app-state");
    if (!state || taken.current) return;
    taken.current = true;
    const code = params.get("github-app-code");
    const refused = params.get("github-app-error");
    const next = new URLSearchParams(params);
    ["github-app-state", "github-app-code", "github-app-error"].forEach((name) => next.delete(name));
    setParams(next, { replace: true });
    if (!code) {
      setOutcome({ ok: false, message: `The GitHub App was not connected: ${refused ?? "GitHub sent no code"}.` });
      return;
    }
    setPending(true);
    gitHubAppApi
      .complete(state, code)
      .then((result) => {
        changed(result.status);
        setOutcome(outcomeOf(result));
      })
      .catch((err) => setOutcome({ ok: false, message: apiErrorMessage(err, "The GitHub App was not connected.") }))
      .finally(() => setPending(false));
  }, [params, setParams, changed]);

  if (!outcome) {
    return pending ? (
      <p role="status" className="flex items-center gap-2 text-sm text-gray-600">
        <Loader2 className="w-4 h-4 animate-spin" /> Connecting the GitHub App…
      </p>
    ) : null;
  }
  return (
    <div
      role={outcome.ok ? "status" : "alert"}
      className={`flex items-start gap-2 rounded-lg border p-3 text-sm ${outcome.ok ? "border-emerald-200 bg-emerald-50 text-emerald-800" : "border-red-200 bg-red-50 text-red-700"}`}
    >
      {outcome.ok ? <CheckCircle className="mt-0.5 w-4 h-4 shrink-0" /> : <XCircle className="mt-0.5 w-4 h-4 shrink-0" />}
      <p className="flex-1">{outcome.message}</p>
      <button type="button" onClick={() => setOutcome(null)} className="text-[13px] font-medium underline">
        Dismiss
      </button>
    </div>
  );
}
