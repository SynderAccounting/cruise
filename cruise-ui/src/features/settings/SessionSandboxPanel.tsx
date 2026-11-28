import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, Loader2, RefreshCw, ShieldAlert, ShieldCheck, ShieldOff, X } from "lucide-react";
import { relativeTime } from "@/features/admin/format";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { settingsApi, type SessionSandboxStatus } from "./api";

/** Its query key: [setting] — the switch's value on the page — refetches it once the switch is saved. */
const sandboxKey = (setting: string | null) => ["admin-sandbox", setting ?? ""];

/**
 * Under Platform admin → Platform settings' Execution & paths: whether the session sandbox can run on this server — what
 * its self-check found at the portal's start or at the last Check again, in bwrap's own words when it cannot — and what
 * the Session sandbox switch above makes of it. On where it cannot run refuses every agent run: that is the red case.
 */
export function SessionSandboxPanel({ setting }: { setting: string | null }) {
  const queryClient = useQueryClient();
  const status = useQuery({ queryKey: sandboxKey(setting), queryFn: settingsApi.sandboxStatus });
  const check = useMutation({
    mutationFn: settingsApi.checkSandbox,
    onSuccess: (fresh) => queryClient.setQueryData(sandboxKey(setting), fresh),
  });
  const data = status.data;

  return (
    <div className="rounded-xl border border-gray-200 bg-surface px-5 py-4">
      <div className="flex flex-wrap items-start gap-x-4 gap-y-2">
        <div className="min-w-0 flex-[1_1_320px]">
          <p className="text-sm font-semibold text-gray-900">Session sandbox on this server</p>
          <p className="mt-0.5 text-[13px] text-gray-600">
            Checked at the portal's start: bwrap, the paths every sandbox shows read-only, and — where it can run — a run as a
            project and one as the root project, from the inside, started the way sessions are. Check again runs it all now. The
            server's own check is{" "}
            <code className="break-all text-[12px]">
              docker exec cruise-service sh /app/check-session-sandbox.sh {data?.reposBase ?? "<repos base path>"}
            </code>
            .
          </p>
        </div>
        <button
          type="button"
          onClick={() => check.mutate()}
          disabled={check.isPending}
          className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
        >
          {check.isPending ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />}
          Check again
        </button>
      </div>
      {status.isLoading && <p className="mt-3 text-sm text-gray-500">Checking…</p>}
      {(status.error || check.error) && (
        <p role="alert" className="mt-3 whitespace-pre-line text-sm text-red-700">
          {apiErrorMessage(check.error ?? status.error, "Could not read the session sandbox's check.")}
        </p>
      )}
      {data && <SandboxVerdict status={data} />}
    </div>
  );
}

function SandboxVerdict({ status }: { status: SessionSandboxStatus }) {
  const { enabled, available } = status;
  const tone =
    enabled && !available
      ? "border-red-200 bg-red-50 text-red-800"
      : available
        ? "border-green-200 bg-green-50 text-green-800"
        : "border-amber-200 bg-amber-50 text-amber-900";
  const Icon = enabled && !available ? ShieldAlert : available ? ShieldCheck : ShieldOff;
  const headline =
    enabled && available
      ? "On — every agent run goes into the sandbox."
      : enabled
        ? "On, but the sandbox cannot run here — every agent run is refused. Fix the server or switch Session sandbox off."
        : available
          ? "Off — agent runs start unsandboxed. The sandbox can run here: switch it on once the server's check passes."
          : "Off — agent runs start unsandboxed, and the sandbox cannot run here yet.";

  return (
    <div className="mt-3 space-y-2">
      <div role={enabled && !available ? "alert" : "status"} className={`flex items-start gap-2 rounded-lg border px-3 py-2 text-sm ${tone}`}>
        <Icon className="mt-0.5 h-4 w-4 shrink-0" />
        <div className="min-w-0">
          <p className="font-medium">{headline}</p>
          {!available && status.reason && <p className="mt-0.5 break-words text-[13px]">Not available: {status.reason}</p>}
        </div>
      </div>
      <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-[13px] text-gray-700">
        {status.bwrap && (
          <>
            <dt className="text-gray-500">bwrap</dt>
            <dd className="min-w-0 break-words">
              {status.version ?? "version unknown"} at <code className="text-[12px]">{status.bwrap}</code>
            </dd>
          </>
        )}
        {status.readOnly.length > 0 && (
          <>
            <dt className="text-gray-500">Read-only</dt>
            <dd className="min-w-0 break-words font-mono text-[12px]">{[...status.readOnly, ...status.tools].join("  ")}</dd>
          </>
        )}
        {status.notMounted.length > 0 && (
          <>
            <dt className="text-gray-500">Left out</dt>
            <dd className="min-w-0 break-words text-[12px]">
              {status.notMounted.map((path) => (
                <span key={path.path} className="mr-3 inline-block">
                  <code>{path.path}</code> ({path.reason})
                </span>
              ))}
            </dd>
          </>
        )}
        {status.bwrap && (
          <>
            <dt className="text-gray-500">Nested namespaces</dt>
            <dd className="min-w-0 break-words">
              {status.noNestedUserns ? "refused inside every sandbox" : `allowed — ${status.nestedUsernsNote ?? "not checked"}`}
            </dd>
          </>
        )}
        <dt className="text-gray-500">Checked</dt>
        <dd>{relativeTime(status.checkedAt)}</dd>
      </dl>
      {status.checks.length > 0 && (
        <div>
          <p className="text-[13px] font-medium text-gray-900">
            From the inside: {status.checks.filter((check) => check.passed).length} of {status.checks.length} passed
            {status.checksRanAt && <span className="font-normal text-gray-500"> · {relativeTime(status.checksRanAt)}</span>}
          </p>
          <ul className="mt-1 space-y-0.5 text-[13px]">
            {status.checks.map((check) => (
              <li key={check.name} className="flex items-start gap-1.5">
                {check.passed ? (
                  <Check className="mt-0.5 h-3.5 w-3.5 shrink-0 text-green-700" aria-label="passed" />
                ) : (
                  <X className="mt-0.5 h-3.5 w-3.5 shrink-0 text-red-700" aria-label="failed" />
                )}
                <span className={`min-w-0 break-words ${check.passed ? "text-gray-700" : "text-red-800"}`}>
                  {check.name}
                  {!check.passed && check.detail && <span className="text-red-700"> — {check.detail}</span>}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
