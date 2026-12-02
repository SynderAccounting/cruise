import { useState, type FormEvent } from "react";
import { Link } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { Loader2, Sparkles } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath, projectPath } from "@/shared/routes";
import { ViewStatus } from "@/features/settings/ViewStatus";
import { usePutSettingEntry } from "@/features/settings/hooks";
import type { ClaudeSubscriptionView, Organization } from "./api";
import { ClaudeApiKeyDialog } from "./ClaudeApiKeyDialog";
import { ClaudeTokenDialog } from "./ClaudeTokenDialog";
import { keySourceText, pausedOn, pauseText, pauseWhy, sourceText } from "./claudeText";
import { CONNECTION_SECTION, ORG_SECTION } from "@/features/settings/workspace/sections";
import {
  CLAUDE_SUBSCRIPTION_KEY,
  useClaudeSubscription,
  useReplaceClaudeApiKey,
  useReplaceClaudeToken,
  useResumeClaude,
  useSwitchClaudeMethod,
} from "./hooks";

/**
 * Claude on Organization settings → Connections → AI Engine API, above the other engines' keys: how the organization's
 * projects run Claude — by its Anthropic API key or by its subscription, as its Defaults for projects say (set there, not
 * here); the API key first — never the key —, Set or Replace key and Resume; then the subscription — never its token, the
 * last four characters — whose Claude plan and usage limits it draws on, Replace token and Resume.
 */
export function OrgClaudeCredentials({ organization }: { organization: Organization }) {
  const { data: view, error, refetch } = useClaudeSubscription();
  if (!view) return <ViewStatus error={error} retry={() => void refetch()} what="the Claude subscription" />;
  return (
    <div className="space-y-4">
      {!organization.localSessions && (
        <p className="rounded-lg border border-blue-200 bg-blue-50 px-4 py-3 text-sm text-blue-800">
          Agent sessions of {organization.name} run on your own agents; the API key or subscription here is used once hosted sessions open.
        </p>
      )}
      <MethodNote organization={organization.name} view={view} />
      <ApiKeyCard organization={organization.name} view={view} />
      <SubscriptionCard organization={organization.name} view={view} />
    </div>
  );
}

/** At the foot of AI Engine API: the organization's projects, each with the Claude credential its runs use — the organization's or its own. */
export function OrgClaudeProjects() {
  const { data: view } = useClaudeSubscription();
  return view ? <ProjectsOnIt view={view} /> : null;
}

/**
 * Which credential the organization's projects run Claude by: one source of truth, `delivery.engine-auth` in Defaults for
 * projects — a project may choose otherwise on its own AI Engine API. Never both: the one chosen is the only one a run gets. When
 * the one chosen is not set and the other is, it says so, with the switch to the one that is.
 */
function MethodNote({ organization, view }: { organization: string; view: ClaudeSubscriptionView }) {
  const orgSlug = useOrgSlug();
  const switchMethod = useSwitchClaudeMethod();
  const onKey = view.method === "API_KEY";
  const keySet = view.apiKey?.configured === true;
  const stranded = onKey ? !keySet && view.organization.configured : !view.organization.configured && keySet;
  if (stranded) {
    const other = onKey ? "the subscription" : "the API key";
    return (
      <div role="status" className="flex flex-wrap items-center gap-3 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
        <span className="flex-1">
          {organization}'s projects run Claude by <span className="font-semibold">{onKey ? "the API key" : "the subscription"}</span>, and
          it is not set — {other} is. Their Claude sessions cannot start; a project that chose for itself on its own AI Engine API
          keeps its choice.
        </span>
        <button
          type="button"
          disabled={switchMethod.isPending}
          onClick={() => switchMethod.mutate(onKey ? "SUBSCRIPTION" : "API_KEY")}
          className="inline-flex items-center gap-2 h-8 px-3 rounded-lg bg-amber-600 text-sm font-medium text-white hover:bg-amber-700 dark:hover:bg-amber-500 disabled:opacity-50"
        >
          {switchMethod.isPending && <Loader2 className="w-4 h-4 animate-spin" aria-hidden="true" />}
          Run Claude by {other}
        </button>
        {switchMethod.error && (
          <span className="basis-full text-red-700">{apiErrorMessage(switchMethod.error, "Could not switch the method.")}</span>
        )}
      </div>
    );
  }
  return (
    <p className="rounded-lg border border-gray-200 bg-surface px-4 py-3 text-sm text-gray-700">
      {organization}'s projects run Claude by{" "}
      <span className="font-semibold text-gray-900">{onKey ? "the API key" : "the subscription"}</span> — Engine auth in{" "}
      <Link to={orgPath(orgSlug, "settings", `section=${ORG_SECTION.defaults}`)} className="font-medium text-blue-700 hover:text-blue-900">
        Defaults for projects
      </Link>
      ; a project may choose otherwise on its own AI Engine API. A run uses only the credential chosen, never both.
    </p>
  );
}

function SubscriptionCard({ organization, view }: { organization: string; view: ClaudeSubscriptionView }) {
  const own = view.organization;
  const [replacing, setReplacing] = useState(false);
  const replace = useReplaceClaudeToken();
  const resume = useResumeClaude();
  const paused = view.projects.filter((project) => project.pause && project.method !== "API_KEY" && project.source !== "PROJECT").length;

  return (
    <section aria-labelledby="claude-subscription" className="bg-surface border border-gray-200 rounded-xl p-6 space-y-3">
      <div className="flex flex-wrap items-start gap-3.5">
        <span aria-hidden="true" className="grid place-items-center w-10 h-10 shrink-0 rounded-lg bg-gray-100">
          <Sparkles className="w-5 h-5 text-orange-700" />
        </span>
        <div className="min-w-[240px] flex-1">
          <h3 id="claude-subscription" className="text-base font-semibold text-gray-900">
            Claude subscription
          </h3>
          <p className="mt-0.5 text-sm text-gray-600">
            {view.method === "API_KEY"
              ? `Used by the projects of ${organization} whose Engine auth sets Claude to subscription.`
              : `Agent sessions in ${organization}'s projects run on this subscription.`}
          </p>
          <p className="mt-2 text-sm">
            {own.source === "ORG" ? (
              <>
                <span className="font-semibold text-green-700">Connected</span>
                <span className="text-gray-700">
                  {" "}
                  · token ending …{own.last4}
                  {own.owner && ` · owner: ${own.owner}`}
                </span>
              </>
            ) : (
              <span className="font-semibold text-gray-700">Not set</span>
            )}
          </p>
          <p className="mt-1 text-sm text-gray-600">
            Sessions use the owner's Claude plan and its usage limits; when a limit is reached, the projects' queues pause
            until it resets.
          </p>
          {own.configured && <OwnerEditor owner={own.owner ?? ""} />}
        </div>
        <button
          type="button"
          onClick={() => setReplacing(true)}
          className="inline-flex items-center h-9 px-3.5 rounded-lg border border-gray-300 bg-surface text-sm font-medium text-gray-700 hover:bg-gray-50"
        >
          {own.configured ? "Replace token" : "Set token"}
        </button>
      </div>
      <p className="text-[13px] text-gray-500">
        Make a new one with <code className="px-1 py-0.5 rounded bg-gray-100 font-mono text-xs">claude setup-token</code> while signed in
        to the owner's Claude account.
      </p>
      {own.pause && (
        <div role="status" className="flex flex-wrap items-center gap-3 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
          <span className="flex-1">
            {pauseWhy(own.pause.kind)} on {pausedOn(own.pause.pausedAt)} · {paused} {paused === 1 ? "project" : "projects"} paused
            <span className="block">{pauseText(own.pause.resumeAt)}</span>
            {own.pause.reason && <span className="block text-[13px] text-amber-800">The CLI said: {own.pause.reason}</span>}
          </span>
          <button
            type="button"
            disabled={resume.isPending}
            onClick={() => resume.mutate({ method: "SUBSCRIPTION" })}
            className="inline-flex items-center gap-2 h-8 px-3 rounded-lg bg-amber-600 text-sm font-medium text-white hover:bg-amber-700 dark:hover:bg-amber-500 disabled:opacity-50"
          >
            {resume.isPending && <Loader2 className="w-4 h-4 animate-spin" aria-hidden="true" />}
            Resume
          </button>
        </div>
      )}
      {resume.error && <p className="text-sm text-red-700">{apiErrorMessage(resume.error, "Could not resume the subscription.")}</p>}
      {replacing && (
        <ClaudeTokenDialog
          title="Replace token"
          owner={own.owner ?? ""}
          saveLabel="Replace token"
          onSave={(token, owner) => replace.mutateAsync({ token, owner })}
          onClose={() => setReplacing(false)}
        />
      )}
    </section>
  );
}

/** The organization's Anthropic API key: its last four characters, Set or Replace key, and Resume when it is paused. */
function ApiKeyCard({ organization, view }: { organization: string; view: ClaudeSubscriptionView }) {
  const key = view.apiKey;
  const [replacing, setReplacing] = useState(false);
  const replace = useReplaceClaudeApiKey();
  const resume = useResumeClaude();
  const paused = view.projects.filter((project) => project.pause && project.method === "API_KEY" && project.apiKeySource === "ORG").length;

  return (
    <section aria-labelledby="claude-api-key" className="bg-surface border border-gray-200 rounded-xl p-6 space-y-3">
      <div className="flex flex-wrap items-start gap-3.5">
        <span aria-hidden="true" className="grid place-items-center w-10 h-10 shrink-0 rounded-lg bg-gray-100">
          <Sparkles className="w-5 h-5 text-orange-700" />
        </span>
        <div className="min-w-[240px] flex-1">
          <h3 id="claude-api-key" className="text-base font-semibold text-gray-900">
            Anthropic API key
          </h3>
          <p className="mt-0.5 text-sm text-gray-600">
            {view.method === "API_KEY"
              ? `Agent sessions in ${organization}'s projects run on this key.`
              : `Used by the projects of ${organization} whose Engine auth sets Claude to API key.`}
          </p>
          <p className="mt-2 text-sm">
            {key?.configured ? (
              <>
                <span className="font-semibold text-green-700">Connected</span>
                <span className="text-gray-700"> · key ending …{key.last4}</span>
              </>
            ) : (
              <span className="font-semibold text-gray-700">Not set</span>
            )}
          </p>
          <p className="mt-1 text-sm text-gray-600">
            Sessions use the key's own credit and rate limits; when its credit runs out, the API refuses it or its rate limit
            holds, the projects' queues pause.
          </p>
        </div>
        <button
          type="button"
          onClick={() => setReplacing(true)}
          className="inline-flex items-center h-9 px-3.5 rounded-lg border border-gray-300 bg-surface text-sm font-medium text-gray-700 hover:bg-gray-50"
        >
          {key?.configured ? "Replace key" : "Set key"}
        </button>
      </div>
      {key?.pause && (
        <div role="status" className="flex flex-wrap items-center gap-3 rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
          <span className="flex-1">
            {pauseWhy(key.pause.kind)} on {pausedOn(key.pause.pausedAt)} · {paused} {paused === 1 ? "project" : "projects"} paused
            <span className="block">{pauseText(key.pause.resumeAt)}</span>
            {key.pause.reason && <span className="block text-[13px] text-amber-800">The CLI said: {key.pause.reason}</span>}
          </span>
          <button
            type="button"
            disabled={resume.isPending}
            onClick={() => resume.mutate({ method: "API_KEY" })}
            className="inline-flex items-center gap-2 h-8 px-3 rounded-lg bg-amber-600 text-sm font-medium text-white hover:bg-amber-700 dark:hover:bg-amber-500 disabled:opacity-50"
          >
            {resume.isPending && <Loader2 className="w-4 h-4 animate-spin" aria-hidden="true" />}
            Resume
          </button>
        </div>
      )}
      {resume.error && <p className="text-sm text-red-700">{apiErrorMessage(resume.error, "Could not resume the key.")}</p>}
      {replacing && (
        <ClaudeApiKeyDialog
          title={key?.configured ? "Replace key" : "Set key"}
          saveLabel={key?.configured ? "Replace key" : "Set key"}
          onSave={(newKey) => replace.mutateAsync(newKey)}
          onClose={() => setReplacing(false)}
        />
      )}
    </section>
  );
}

/**
 * The owner's name alone, without the token: the imported subscription's owner says "Imported from the server's
 * environment" until a manager names the person whose subscription it is. Saved through the settings pages' own write.
 */
function OwnerEditor({ owner }: { owner: string }) {
  const qc = useQueryClient();
  const put = usePutSettingEntry();
  const [editing, setEditing] = useState(false);
  const [value, setValue] = useState(owner);
  const [error, setError] = useState<string | null>(null);

  const save = (event: FormEvent) => {
    event.preventDefault();
    if (!value.trim()) return setError("Name whose Claude account the token belongs to.");
    setError(null);
    put.mutate(
      { key: "CLAUDE_SUBSCRIPTION_OWNER", level: "ORG", value: value.trim() },
      {
        onSuccess: () => {
          void qc.invalidateQueries({ queryKey: CLAUDE_SUBSCRIPTION_KEY });
          setEditing(false);
        },
        onError: (err) => setError(apiErrorMessage(err, "Could not save the owner.")),
      },
    );
  };

  if (!editing) {
    return (
      <button
        type="button"
        onClick={() => {
          setValue(owner);
          setEditing(true);
        }}
        className="mt-1 text-[13px] font-medium text-blue-700 hover:text-blue-900"
      >
        Edit owner
      </button>
    );
  }
  return (
    <form onSubmit={save} className="mt-2 flex flex-wrap items-center gap-2" noValidate>
      <label className="sr-only" htmlFor="claude-owner">
        Owner
      </label>
      <input
        id="claude-owner"
        className="input h-8 w-64"
        value={value}
        maxLength={200}
        autoFocus
        onChange={(e) => setValue(e.target.value)}
        onKeyDown={(e) => e.key === "Escape" && setEditing(false)}
      />
      <button
        type="submit"
        disabled={put.isPending}
        className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
      >
        {put.isPending && <Loader2 className="w-3.5 h-3.5 animate-spin" aria-hidden="true" />}
        Save
      </button>
      <button
        type="button"
        onClick={() => setEditing(false)}
        className="px-3 py-1.5 text-xs font-medium text-gray-700 bg-surface border border-gray-300 rounded-md hover:bg-gray-50"
      >
        Cancel
      </button>
      {error && <p className="basis-full text-sm text-red-700">{error}</p>}
    </form>
  );
}

function ProjectsOnIt({ view }: { view: ClaudeSubscriptionView }) {
  const orgSlug = useOrgSlug();
  const resume = useResumeClaude();
  return (
    <section aria-labelledby="claude-projects" className="bg-surface border border-gray-200 rounded-xl p-6">
      <h3 id="claude-projects" className="text-base font-semibold text-gray-900">
        Projects
      </h3>
      <p className="mt-0.5 text-sm text-gray-600">A project can use its own token or key instead, in its settings.</p>
      <div className="mt-4 relative overflow-x-auto">
        <table className="mt-4 w-full text-sm">
          <thead>
            <tr className="text-left text-xs font-semibold uppercase tracking-wider text-gray-500">
              <th scope="col" className="py-2 pr-4">
                Project
              </th>
              <th scope="col" className="py-2 pr-4">
                Claude
              </th>
              <th scope="col" className="py-2 pr-4">
                Sessions
              </th>
              <th scope="col" className="py-2">
                <span className="sr-only">Settings</span>
              </th>
            </tr>
          </thead>
          <tbody className="divide-y divide-gray-100">
            {view.projects.map((project) => {
              const onKey = project.method === "API_KEY";
              const inUse = onKey ? project.apiKeySource : project.source;
              return (
                <tr key={project.id}>
                  <th scope="row" className="py-2.5 pr-4 text-left font-medium text-gray-900">
                    {project.name}
                  </th>
                  <td className="py-2.5 pr-4 text-gray-700">
                    {onKey ? keySourceText(project.apiKeySource, project.apiKeyLast4) : sourceText(project.source, project.last4, project.owner)}
                  </td>
                  <td className="py-2.5 pr-4">
                    {project.pause ? (
                      <span className="inline-flex items-center gap-2">
                        <span
                          title={`${pauseWhy(project.pause.kind)} · ${pauseText(project.pause.resumeAt)}`}
                          className="inline-flex px-2 py-0.5 rounded-full bg-amber-50 text-amber-800 text-xs font-semibold"
                        >
                          Paused
                        </span>
                        {inUse === "PROJECT" && (
                          <button
                            type="button"
                            disabled={resume.isPending}
                            onClick={() => resume.mutate({ projectId: project.id })}
                            className="text-xs font-medium text-amber-800 underline disabled:opacity-50"
                          >
                            Resume
                          </button>
                        )}
                      </span>
                    ) : inUse === "NONE" ? (
                      <span className="inline-flex px-2 py-0.5 rounded-full border border-gray-200 text-gray-500 text-xs font-semibold">Cannot start</span>
                    ) : (
                      <span className="inline-flex px-2 py-0.5 rounded-full bg-green-50 text-green-700 text-xs font-semibold">Running</span>
                    )}
                  </td>
                  <td className="py-2.5 text-right">
                    <Link
                      to={projectPath(orgSlug, project.key, "settings", `section=${CONNECTION_SECTION.engines}`)}
                      className="text-[13px] font-medium text-blue-700 hover:text-blue-900"
                    >
                      Project settings
                    </Link>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </section>
  );
}
