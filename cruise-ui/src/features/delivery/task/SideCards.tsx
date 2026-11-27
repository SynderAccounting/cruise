import { forwardRef, useState, type ReactNode } from "react";
import { ChevronDown, ExternalLink, FlaskConical, Sparkles } from "lucide-react";
import type { AgentInfo, DeliveryPhase, DeliveryTask, EngineInfo, SkillSource } from "../api";
import { useExpertSkills, useQaStatus } from "../hooks";
import { phaseLabels } from "../phaseLabels";
import { cn } from "@/shared/ui/utils";
import { Tooltip } from "@/shared/ui/Tooltip";
import { Refusal } from "@/shared/ui/Refusal";
import { EXPERT_PHASES, executorLabel, PHASES, phaseRunnerHint, phaseStarted, ranByText } from "./model";
import { mayRunAsMe, NO_REPOS_REASON, type TaskFacts } from "./state";

function Row({ term, children }: { term: string; children: ReactNode }) {
  return (
    <>
      <dt className="text-faint">{term}</dt>
      <dd className="min-w-0 [overflow-wrap:anywhere]">{children}</dd>
    </>
  );
}

/**
 * Details: where the task is tracked, who tests it and where, who started it, whose GitHub account its work
 * runs under — with Run as me — and the Autopilot switch. Two pairs of columns on a tablet, one on a computer's rail.
 */
export function DetailsCard({
  task: t,
  facts,
  jiraHref,
  me,
  twoColumns,
  isPending,
  ownerPending,
  onSetOwner,
  onToggleAutopilot,
}: {
  task: DeliveryTask;
  facts: TaskFacts;
  jiraHref: string | undefined;
  me: string | null;
  twoColumns: boolean;
  isPending: boolean;
  ownerPending: boolean;
  onSetOwner: (email: string | null) => void;
  onToggleAutopilot: (enabled: boolean) => void;
}) {
  const primary = t.links.find((l) => l.primary);
  // Why you may not act on the task at all, by the server's rule: the owner's buttons and the switch say it.
  const refusal = t.actionRefusal ?? null;
  const autopilotReason = refusal ?? (facts.isDone ? "The task is done." : facts.noRepos ? NO_REPOS_REASON : null);
  return (
    <section aria-label="Details" className="rounded-xl border border-border bg-surface p-4">
      <h2 className="mb-3 text-[15px] font-semibold text-fg">Details</h2>
      <dl className={cn("grid gap-x-3.5 gap-y-2.5 text-[13px]", twoColumns ? "grid-cols-[max-content_minmax(0,1fr)] tablet:grid-cols-[max-content_minmax(0,1fr)_max-content_minmax(0,1fr)]" : "grid-cols-[max-content_minmax(0,1fr)]")}>
        {t.tracker === "JIRA" ? (
          <Row term="Jira">
            <a href={jiraHref} target="_blank" rel="noopener noreferrer" className="text-link hover:underline">
              {t.jiraStatus ?? t.issueKey}
            </a>
          </Row>
        ) : t.tracker === "GITHUB" ? (
          <Row term="GitHub issue">
            {primary?.url ? (
              <a href={primary.url} target="_blank" rel="noopener noreferrer" className="font-mono text-link hover:underline">
                {primary.externalId}
              </a>
            ) : (
              <span className="font-mono">{primary?.externalId ?? "—"}</span>
            )}
            {primary?.state === "CLOSED" && " (closed)"}
            {primary?.state === "GONE" && " (deleted)"}
          </Row>
        ) : (
          <Row term="Tracker">None — made in Cruise</Row>
        )}
        {t.qaTester && <Row term="QA tester">{t.qaTester}</Row>}
        {(t.testServer || t.testServerUrl) && (
          <Row term="Test server">
            {t.testServerUrl ? (
              <a href={t.testServerUrl} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 text-link hover:underline">
                {t.testServer ?? t.testServerUrl}
                <ExternalLink className="h-3 w-3" aria-hidden="true" />
              </a>
            ) : (
              t.testServer
            )}
          </Row>
        )}
        <Row term="Started by">{t.startedBy ?? "—"}</Row>
        {/* Whose GitHub account the work is attributed to: a PR, a push or a review request carries this person's name, and a
            missing personal token silently means the shared token instead. The owner is sticky — hand-overs are explicit. */}
        <Row term="GitHub">
          {t.githubTokenOwner ? (
            <span title="PRs, pushes and review traffic for this task use this user's saved GitHub token, and commits are authored under their GitHub account.">
              {t.githubTokenOwner}
              {!t.operatorEmail && <span className="text-faint"> · from Jira's assignee</span>}
            </span>
          ) : (
            <span
              className="font-semibold text-amber-800"
              title={
                t.githubOwnerEmail
                  ? `${t.githubOwnerEmail} owns this task but has no GitHub token saved — the work runs under the shared token, which is not their account. They add one for this project on My profile.`
                  : "This task has no owner (nobody claimed it and the Jira issue is unassigned) — the work runs under the shared token."
              }
            >
              Shared token
            </span>
          )}
          {mayRunAsMe(t, me) && (
            <>
              {" · "}
              <Refusal reason={refusal} side="left">
                {(refused) => (
                  <button
                    type="button"
                    {...refused}
                    onClick={() => !refusal && onSetOwner(me)}
                    disabled={ownerPending}
                    title={
                      refusal ? undefined : "Run this task's GitHub work under your token from now on. Pull requests already opened keep the account that created them."
                    }
                    className={cn("font-medium disabled:opacity-50", refusal ? "cursor-not-allowed text-faint" : "text-link hover:underline")}
                  >
                    Run as me
                  </button>
                )}
              </Refusal>
            </>
          )}
          {t.operatorEmail && t.mayHandOver && (
            <>
              {" · "}
              <Refusal reason={refusal} side="left">
                {(refused) => (
                  <button
                    type="button"
                    {...refused}
                    onClick={() => !refusal && onSetOwner(null)}
                    disabled={ownerPending}
                    title={refusal ? undefined : "Drop the claim so Jira's assignee owns the task again."}
                    className={cn("disabled:opacity-50", refusal ? "cursor-not-allowed text-faint" : "text-muted hover:underline")}
                  >
                    Clear owner
                  </button>
                )}
              </Refusal>
            </>
          )}
        </Row>
        <Row term="Autopilot">
          <Refusal
            reason={autopilotReason}
            hint="Autopilot: the task approves and starts each next phase by itself — it stops at the QA phases, which people drive, and at DONE. Turn off to approve each phase yourself."
            side="left"
          >
            {(refused) => (
              <button
                type="button"
                role="switch"
                aria-checked={t.autopilot}
                {...refused}
                aria-disabled={!!autopilotReason || isPending}
                onClick={() => !autopilotReason && !isPending && onToggleAutopilot(!t.autopilot)}
                className={cn("inline-flex min-h-[24px] items-center gap-2 text-fg-2", (autopilotReason || isPending) && "cursor-not-allowed opacity-60")}
              >
                <span className={cn("relative inline-block h-4 w-7 shrink-0 rounded-full transition-colors", t.autopilot ? "bg-blue-600" : "bg-toggle-off")}>
                  <span className={cn("absolute top-0.5 h-3 w-3 rounded-full bg-white transition-[left]", t.autopilot ? "left-3.5" : "left-0.5")} />
                </span>
                {t.autopilot ? "On" : "Off"}
              </button>
            )}
          </Refusal>
        </Row>
      </dl>
    </section>
  );
}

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

const SOURCE_TEXT: Record<SkillSource, string> = {
  gstack: "text-gray-600",
  superpowers: "text-purple-700",
};

/** The expert skills each phase runs with, shown on demand. */
function PhaseSkillList({ currentPhase }: { currentPhase: DeliveryPhase }) {
  const { data: expertSkills } = useExpertSkills();
  return (
    <div className="mt-2 rounded-md border border-border-soft bg-surface-2 px-2.5 py-2">
      <div className="mb-1.5 flex items-center gap-2 text-[10px] font-medium uppercase tracking-wide text-faint">
        Skills per phase
        <span className="flex items-center gap-2 normal-case tracking-normal">
          <span className="font-mono text-gray-600">gstack</span>
          <span className="font-mono text-purple-700">superpowers</span>
        </span>
      </div>
      <dl className="flex flex-col gap-1">
        {EXPERT_PHASES.map((p) => {
          const skills = expertSkills?.[p];
          if (!skills || skills.length === 0) return null;
          return (
            <div key={p} className="flex items-baseline gap-2">
              <dt className={cn("w-20 shrink-0 text-[11px] font-medium", p === currentPhase ? "text-purple-700" : "text-muted")}>{phaseLabels[p]}</dt>
              <dd className="flex min-w-0 flex-wrap items-baseline text-[11px] leading-relaxed">
                {skills.map((s, i) => (
                  <span key={`${s.source}:${s.name}`} className="whitespace-nowrap">
                    {i > 0 && <span className="px-1 text-gray-300">·</span>}
                    <span className={cn("font-mono", SOURCE_TEXT[s.source as SkillSource] ?? "text-gray-600")} title={`${s.source} — ${s.desc}`}>
                      {s.source === "superpowers" ? s.name.replace(/^superpowers:/, "") : s.name}
                    </span>
                  </span>
                ))}
              </dd>
            </div>
          );
        })}
      </dl>
    </div>
  );
}

/**
 * Run settings: Expert mode and who runs each phase — open while either can still change something, folded
 * with a word of why once every phase they cover has run.
 */
export const RunSettingsCard = forwardRef<
  HTMLDetailsElement,
  {
    task: DeliveryTask;
    open: boolean;
    onOpenChange: (open: boolean) => void;
    canAssignExecutors: boolean;
    assignablePhases: string[];
    agents: AgentInfo[];
    engines: EngineInfo[];
    executorDefaults: Record<string, string>;
    executorsPending: boolean;
    onToggleExpert: (phase: DeliveryPhase, enabled: boolean) => void;
    onSetExecutors: (executors: Record<string, string>) => void;
  }
>(function RunSettingsCard(
  { task: t, open, onOpenChange, canAssignExecutors, assignablePhases, agents, engines, executorDefaults, executorsPending, onToggleExpert, onSetExecutors },
  ref,
) {
  const [skills, setSkills] = useState(false);
  const currentIdx = PHASES.indexOf(t.phase);
  const isRunning = t.phaseStatus === "RUNNING";
  const expertOpen = EXPERT_PHASES.filter((p) => PHASES.indexOf(p) > currentIdx || (p === t.phase && !isRunning));
  const executorOpen = canAssignExecutors ? assignablePhases.filter((p) => !phaseStarted(t, p as DeliveryPhase)) : [];
  const changeable = Array.from(new Set([...expertOpen, ...executorOpen.map((p) => p as DeliveryPhase)]));
  const summary =
    t.phase === "DONE" || changeable.length === 0
      ? "nothing left to change"
      : `${changeable.map((p) => phaseLabels[p]).join(", ").replace(/, ([^,]*)$/, " and $1")} can still change`;
  return (
    <details
      ref={ref}
      open={open}
      onToggle={(e) => onOpenChange((e.currentTarget as HTMLDetailsElement).open)}
      className="group rounded-xl border border-border bg-surface px-4 py-3"
    >
      <summary className="flex min-h-6 cursor-pointer list-none items-start gap-2 text-sm font-semibold text-fg [&::-webkit-details-marker]:hidden">
        <span className="min-w-0 flex-1">
          <span className="whitespace-nowrap">Run settings</span> <span className="text-[13px] font-normal text-muted">— {summary}</span>
        </span>
        <ChevronDown className="mt-0.5 h-4 w-4 shrink-0 text-faint transition-transform group-open:rotate-180" aria-hidden="true" />
      </summary>
      <div className="mt-3 flex flex-col gap-4">
        <div>
          <p className="mb-1.5 inline-flex items-center gap-1 text-xs font-medium text-muted">
            <Sparkles className="h-3.5 w-3.5 text-purple-500" aria-hidden="true" /> Expert mode
          </p>
          <div className="flex flex-wrap items-center gap-1.5">
            {EXPERT_PHASES.map((p) => {
              const on = t.expertPhases.includes(p);
              const past = PHASES.indexOf(p) < currentIdx;
              const runningHere = p === t.phase && isRunning;
              const reason = past || t.phase === "DONE" ? "Phase already completed" : runningHere ? "Phase is running" : (t.actionRefusal ?? null);
              return (
                <Refusal key={p} reason={reason}>
                  {(refused) => (
                    <button
                      type="button"
                      onClick={() => !reason && onToggleExpert(p, !on)}
                      aria-pressed={on}
                      {...refused}
                      className={cn(
                        "inline-flex h-8 items-center gap-1 rounded-full border px-2.5 text-xs font-medium",
                        on ? "border-purple-300 bg-purple-100 text-purple-700" : "border-border bg-surface text-muted hover:bg-sunken",
                        reason && "cursor-not-allowed opacity-50",
                      )}
                    >
                      {on && <Sparkles className="h-3 w-3" aria-hidden="true" />}
                      {phaseLabels[p]}
                    </button>
                  )}
                </Refusal>
              );
            })}
          </div>
          <button type="button" onClick={() => setSkills((v) => !v)} className="mt-1.5 text-xs font-medium text-link hover:underline">
            {skills ? "Hide skills per phase" : "Skills per phase"}
          </button>
          {skills && <PhaseSkillList currentPhase={t.phase} />}
        </div>
        {canAssignExecutors && assignablePhases.length > 0 && (
          <div>
            <p className="mb-1.5 text-xs font-medium text-muted">Who runs it</p>
            <div className="flex flex-col gap-2">
              {assignablePhases.map((phaseName) => {
                const phase = phaseName as DeliveryPhase;
                const started = phaseStarted(t, phase);
                const locked = started || (t.phase === phase && isRunning);
                const runner = t.phaseRunners[phaseName];
                const defaultExecutor = executorDefaults[phaseName];
                // Once the phase has started there is nothing left to choose: say who has it, from its run.
                if (locked && runner) {
                  return (
                    <div key={phaseName} className="flex items-center justify-between gap-2 text-[13px] text-muted">
                      <span>{phaseLabels[phase]}</span>
                      <Tooltip content={phaseRunnerHint(runner, engines)} side="left">
                        <span className="text-right font-medium text-fg-2">{ranByText(runner, agents)}</span>
                      </Tooltip>
                    </div>
                  );
                }
                return (
                  <label key={phaseName} className="flex flex-wrap items-center justify-between gap-2 text-[13px] text-muted">
                    {phaseLabels[phase]}
                    <select
                      id={`executor-${phaseName}`}
                      className="input h-9 w-auto min-w-0 max-w-full flex-1 py-0 text-[13px] tablet:max-w-[220px]"
                      disabled={locked || executorsPending}
                      title={
                        locked
                          ? `${phaseLabels[phase]} has already started — the executor is chosen when a phase begins.`
                          : "Default follows Settings → Project → Phase execution. Local keeps this task's phase on this server whatever that says. An agent picks the work up through the agent API on its own machine."
                      }
                      value={t.phaseExecutors[phaseName] ?? ""}
                      onChange={(e) => {
                        const next = { ...t.phaseExecutors };
                        if (e.target.value === "") delete next[phaseName];
                        else next[phaseName] = e.target.value;
                        onSetExecutors(next);
                      }}
                    >
                      <option value="">{defaultExecutor ? `Default — ${executorLabel(defaultExecutor)}` : "Default (global setting)"}</option>
                      <option value="local">Local (this server)</option>
                      <option value="external">Any external agent</option>
                      {/* Named with its owner: the work runs on that person's machine, and its pull request comes from their account. */}
                      {agents
                        .filter((a) => a.status === "ACTIVE" && a.phases.includes(phaseName))
                        .map((a) => (
                          <option key={a.id} value={`external:${a.name}`}>{`${a.name} — ${a.ownerEmail}`}</option>
                        ))}
                    </select>
                  </label>
                );
              })}
            </div>
            <p className="mt-1.5 text-xs text-faint">
              For this task only, and only before the phase starts; once it has, this says who ran it. Phases missing here have no registered agent that serves
              them. Review follows the agent that ran Implement.
            </p>
          </div>
        )}
      </div>
    </details>
  );
});
