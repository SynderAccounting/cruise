import type { ReactNode } from "react";
import { ExternalLink } from "lucide-react";
import type { DeliveryTask } from "../api";
import { cn } from "@/shared/ui/utils";
import { Refusal } from "@/shared/ui/Refusal";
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
