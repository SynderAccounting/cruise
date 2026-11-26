import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle, Loader2, XCircle } from "lucide-react";
import { apiClient } from "@/shared/api/client";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { CHECKLIST_KEY } from "@/features/organization/checklist";

/** Organization settings → Connections → Jira, connected through Atlassian: never the token. */
export interface JiraAtlassianStatus {
  /** Whether this server can offer Connect with Atlassian: its Atlassian app is set up. */
  available: boolean;
  connected: boolean;
  siteUrl: string | null;
  account: string | null;
  connectedBy: string | null;
  connectedAt: string | null;
}

const BASE = "/api/org/jira/atlassian";
const STATUS_KEY = ["jira-atlassian"] as const;

const jiraAtlassianApi = {
  get: () => apiClient.get<JiraAtlassianStatus>(BASE).then((r) => r.data),
  start: () => apiClient.post<{ authorizeUrl: string }>(`${BASE}/start`).then((r) => r.data),
  complete: (state: string, code: string) =>
    apiClient.post<JiraAtlassianStatus>(`${BASE}/complete`, { state, code }).then((r) => r.data),
  disconnect: () => apiClient.delete<JiraAtlassianStatus>(BASE).then((r) => r.data),
};

/**
 * After a connect or a disconnect: this panel, the settings pages — the Jira card's status, the Jira URL — Get started's
 * Jira step and the delivery config read again, as after any connection's save.
 */
function useJiraAtlassianChanged() {
  const qc = useQueryClient();
  return (status: JiraAtlassianStatus) => {
    qc.setQueryData(STATUS_KEY, status);
    qc.invalidateQueries({ queryKey: ["settings"] });
    qc.invalidateQueries({ queryKey: CHECKLIST_KEY });
    qc.invalidateQueries({ queryKey: ["delivery-config"] });
  };
}

/**
 * Connect with Atlassian on the Jira card: Cruise works in Jira as the Atlassian account a manager signs in with on
 * Atlassian's page — the bot's — instead of the email and API token below. Connected, it says which site and account, and
 * offers Reconnect and Disconnect; a server without the Atlassian app shows nothing.
 */
export function JiraAtlassianPanel() {
  const { data: status } = useQuery({ queryKey: STATUS_KEY, queryFn: jiraAtlassianApi.get });
  const changed = useJiraAtlassianChanged();
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const start = useMutation({
    mutationFn: jiraAtlassianApi.start,
    onSuccess: ({ authorizeUrl }) => window.location.assign(authorizeUrl),
    onError: (err) => setError(apiErrorMessage(err, "Could not start connecting Jira.")),
  });
  const disconnect = useMutation({
    mutationFn: jiraAtlassianApi.disconnect,
    onSuccess: (next) => {
      setConfirming(false);
      changed(next);
    },
    onError: (err) => setError(apiErrorMessage(err, "Could not disconnect Jira.")),
  });
  if (!status?.available) return null;

  const busy = start.isPending || disconnect.isPending;
  const button =
    "inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium rounded-lg disabled:opacity-50 transition-colors whitespace-nowrap";
  return (
    <div className="mt-4 rounded-lg border border-gray-200 bg-gray-50 p-3.5">
      <div className="flex flex-wrap items-center gap-3">
        <div className="min-w-[220px] flex-1 text-[13px] text-gray-700">
          {status.connected ? (
            <>
              <p>
                <span className="font-medium text-gray-900">Connected through Atlassian</span> to{" "}
                <a href={status.siteUrl ?? undefined} target="_blank" rel="noreferrer" className="text-blue-700 hover:underline">
                  {status.siteUrl}
                </a>{" "}
                as {status.account}.
              </p>
              <p className="mt-0.5 text-gray-500">
                {status.connectedBy && `By ${status.connectedBy}`}
                {status.connectedAt && ` on ${new Date(status.connectedAt).toLocaleDateString()}`}. The email and API token below
                are not used while it is connected.
              </p>
            </>
          ) : (
            <p>
              <span className="font-medium text-gray-900">Connect with Atlassian</span> instead of an API token: sign in on
              Atlassian&apos;s page as the account Cruise works in Jira as — the bot&apos;s — and allow access to the site.
            </p>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {confirming ? (
            <>
              <span className="text-[13px] text-gray-700">Disconnect? Jira falls back to the API token, if one is set.</span>
              <button
                type="button"
                disabled={busy}
                onClick={() => disconnect.mutate()}
                className={`${button} text-white bg-red-600 hover:bg-red-700 dark:hover:bg-red-500`}
              >
                {disconnect.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                Disconnect
              </button>
              <button
                type="button"
                disabled={busy}
                onClick={() => setConfirming(false)}
                className={`${button} text-gray-700 bg-surface border border-gray-300 hover:bg-gray-50`}
              >
                Cancel
              </button>
            </>
          ) : (
            <>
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
                {status.connected ? "Reconnect" : "Connect with Atlassian"}
              </button>
              {status.connected && (
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => {
                    setError(null);
                    setConfirming(true);
                  }}
                  className={`${button} text-gray-700 bg-surface border border-gray-300 hover:bg-gray-50`}
                >
                  Disconnect
                </button>
              )}
            </>
          )}
        </div>
      </div>
      {error && <p className="mt-2 text-[13px] text-red-700">{error}</p>}
    </div>
  );
}

/**
 * Atlassian's return to Organization settings (`?jira-state=…&jira-code=…`, or `&jira-error=…`): the connection is
 * completed once, as the signed-in manager, the address is cleaned, and the outcome stays on the page until dismissed.
 */
export function JiraConnectReturn() {
  const [params, setParams] = useSearchParams();
  const changed = useJiraAtlassianChanged();
  const taken = useRef(false);
  const [pending, setPending] = useState(false);
  const [outcome, setOutcome] = useState<{ ok: boolean; message: string } | null>(null);

  useEffect(() => {
    const state = params.get("jira-state");
    if (!state || taken.current) return;
    taken.current = true;
    const code = params.get("jira-code");
    const refused = params.get("jira-error");
    const next = new URLSearchParams(params);
    ["jira-state", "jira-code", "jira-error"].forEach((name) => next.delete(name));
    setParams(next, { replace: true });
    if (!code) {
      setOutcome({ ok: false, message: `Jira was not connected: ${refused ?? "Atlassian sent no code"}.` });
      return;
    }
    setPending(true);
    jiraAtlassianApi
      .complete(state, code)
      .then((status) => {
        changed(status);
        setOutcome({ ok: true, message: `Jira is connected through Atlassian to ${status.siteUrl} as ${status.account}.` });
      })
      .catch((err) => setOutcome({ ok: false, message: apiErrorMessage(err, "Jira was not connected.") }))
      .finally(() => setPending(false));
  }, [params, setParams, changed]);

  if (!outcome) {
    return pending ? (
      <p role="status" className="flex items-center gap-2 text-sm text-gray-600">
        <Loader2 className="w-4 h-4 animate-spin" /> Connecting Jira…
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
