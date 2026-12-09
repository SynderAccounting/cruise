import type { DeliveryPhase, DeliveryTask, PhaseDocument, QaClarificationView, RepoTargetInfo, TaskLink } from "../api";
import { phaseLabels } from "../phaseLabels";
import { checkedAgo, executorLabel, formatDuration, formatTimeShort, isHandingOver, isPreparing, isQaPhase, nextPhase, PHASES, phaseStarted, prLabel } from "./model";

/**
 * What the task page shows, worked out once from the task: the facts every part
 * asks, the Now card, the Needs attention rows and the header's buttons. Pure — the page renders these and maps each
 * action to its mutation, so a state reads the same in the header, the phone's action bar and the menu.
 */

/** What the page knows besides the task: the organization, the person, the project's settings and the documents. */
export interface TaskContext {
  qa: boolean;
  me: string | null;
  approvalThreshold: number;
  /** The project's base branch; null while it names none — nothing is assumed in its place. */
  baseBranch: string | null;
  executorDefaults: Record<string, string>;
  docs: PhaseDocument[];
  localSessionsReason: string | null;
  canAssignExecutors: boolean;
}

export interface TaskFacts {
  canStart: boolean;
  isRunning: boolean;
  preparing: boolean;
  handingOver: boolean;
  canAdvance: boolean;
  canForceApprove: boolean;
  isDone: boolean;
  noRepos: boolean;
  qaStarted: boolean;
  /** Something of the task has run or runs: a phase has a start time. */
  anythingStarted: boolean;
  anyPr: boolean;
  next: DeliveryPhase;
  latestClarification: QaClarificationView | null;
  /** Changes by review cannot run now; Full rework still can. Same rule as the backend's requestChanges guard. */
  reviewChangesDisabled: boolean;
  canDuplicateOf: boolean;
  primaryLink: TaskLink | null;
  needsAttentionForIssue: boolean;
  /** Why Resolve conflicts cannot start right now; null when it can. The server refuses the same cases. */
  mergeBlockedReason: string | null;
  canEditPhases: boolean;
  hasGuardrailWarning: boolean;
  handoverFailed: boolean;
}

export const NO_REPOS_REASON = "No repositories on this task — pick them first (Pull requests → Set repositories).";
export const CANNOT_ACT_ON_QA_REASON =
  "The QA phase — starting it and approving it — is for the QA role. Ask QA, or add the dev-testing label to the Jira issue to do it yourself.";

export function deriveFacts(t: DeliveryTask, ctx: TaskContext): TaskFacts {
  const isRunning = t.phaseStatus === "RUNNING";
  const isDone = t.phase === "DONE";
  const canAdvance = t.phaseStatus === "WAITING_APPROVAL" || t.phaseStatus === "COMPLETED";
  // The item the task was made from — a GitHub task has exactly one. Closed or deleted while the task still runs, and
  // no repository has a merged pull request yet, needs a person's call: keep going, or stop the task.
  const primaryLink = t.links.find((l) => l.primary) ?? null;
  const issueGone = t.tracker === "GITHUB" && (primaryLink?.state === "CLOSED" || primaryLink?.state === "GONE");
  return {
    canStart: t.phaseStatus === "PENDING" || t.phaseStatus === "FAILED",
    isRunning,
    preparing: isPreparing(t),
    handingOver: isHandingOver(t),
    canAdvance,
    canForceApprove: t.phaseStatus === "FAILED" && t.approvableDespiteFailure,
    isDone,
    noRepos: t.repoTargets.length === 0,
    // QA runs no agent session, so "has this phase started?" cannot live in phaseStatus — it is the QA row in
    // phaseTimings, stamped by Start QA and by the autopilot's own accepted deploy.
    qaStarted: t.phaseTimings.some((pt) => pt.phase === "PREPARATION" && pt.startedAt !== null),
    anythingStarted: t.phaseTimings.some((pt) => pt.startedAt !== null),
    anyPr: t.repoTargets.some((rt) => !!rt.prUrl),
    next: nextPhase(t),
    latestClarification: t.qaClarifications.length > 0 ? t.qaClarifications[t.qaClarifications.length - 1] : null,
    // On QA the review mode is the manual rework of the open PR, available from any status. Off QA it is the in-place
    // rework: valid once the session stopped, whether it finished or gave up — a failed phase keeps its branch, commits
    // and PR, so feedback is the cheap fix and Full rework, which deletes all three, stays the fallback.
    reviewChangesDisabled: isDone || (!isQaPhase(t.phase) && t.phaseStatus !== "WAITING_APPROVAL" && t.phaseStatus !== "FAILED"),
    // Only before anything has happened on the task — past that the work is this task's own.
    canDuplicateOf: t.phase === t.phases[0] && t.phaseStatus === "PENDING" && t.repoTargets.every((r) => !r.branchCreated && !r.prUrl),
    primaryLink,
    needsAttentionForIssue: issueGone && !isDone && !t.repoTargets.some((rt) => rt.prState === "MERGED"),
    mergeBlockedReason: isDone
      ? "The task is done."
      : isRunning
        ? "Something is running on this task — wait for it to finish."
        : ctx.localSessionsReason,
    canEditPhases: !isRunning && !isDone,
    // Any repo's plan.md carrying a real Decomposition section — parsed server-side, the heading alone means nothing.
    // Only until Implement starts: past that the plan's split is history, not a warning.
    hasGuardrailWarning:
      PHASES.indexOf(t.phase) <= PHASES.indexOf("IMPLEMENT") && !phaseStarted(t, "IMPLEMENT") && ctx.docs.some((d) => d.phase === "PLAN" && d.decompositionFlagged),
    handoverFailed: t.jiraHandover?.state === "FAILED" && canAdvance && !isDone,
  };
}

// ---------------------------------------------------------------------------------------------------------------- Now

/** The band's colour says whose move it is: work going on, your turn, a failure, waiting on others, done. */
export type NowTone = "blue" | "amber" | "red" | "gray" | "green";

export interface NowFooter {
  kind: "waiting" | "next" | "idle";
  strong: string;
  text: string;
  /** Next: the executor can still be changed in Run settings. */
  canChange?: boolean;
}

export interface NowState {
  tone: NowTone;
  /** "Testing · with people" — the band says "Now · " before it, the header's pill shows it as it is. */
  label: string;
  /** "since 15.10 14:44" — when the state began; null when unknown. */
  since: string | null;
  /** "4d 19h" — how long it has lasted, the part a phone keeps. */
  duration: string | null;
  headline: string;
  body: string | null;
  /** Research's conflicts, one per line under the body. */
  list?: string[];
  /** The answer to Research's conflicts given in the task's Slack channel: who, when, what. */
  answer?: { by: string | null; at: string | null; text: string };
  footer: NowFooter | null;
}

/** Where a phase runs if started now: the task's own executor, else the project's default. */
export function whereItRuns(t: DeliveryTask, phase: DeliveryPhase, ctx: TaskContext): string {
  const executor = t.phaseExecutors[phase] ?? ctx.executorDefaults[phase] ?? "local";
  if (executor === "local") return "on this server";
  if (executor === "external") return "on the first external agent that takes it";
  return `on ${executorLabel(executor)}`;
}

function documentName(t: DeliveryTask, ctx: TaskContext): string {
  const doc = ctx.docs.find((d) => d.phase === t.phase);
  return doc ? doc.fileName : `${t.phase.toLowerCase()}.md`;
}

function running(since: string | null, now = new Date().toISOString()) {
  return since ? { since: `since ${formatTimeShort(since)}`, duration: formatDuration(since, now) } : { since: null, duration: null };
}


/** "42 min", "2 h 5 min": how long a QA agent has been silent. */
function minutesText(minutes: number): string {
  if (minutes < 60) return `${minutes} min`;
  const rest = minutes % 60;
  return rest === 0 ? `${Math.floor(minutes / 60)} h` : `${Math.floor(minutes / 60)} h ${rest} min`;
}

/** The open pull requests of the task and how many already meet the approval rule. */
function reviewProgress(t: DeliveryTask, threshold: number) {
  const open = t.repoTargets.filter((rt) => rt.prUrl && rt.prState !== "MERGED" && rt.prState !== "CLOSED");
  const approved = (rt: RepoTargetInfo) => rt.approvalCount >= threshold && rt.humanApprovalCount > 0;
  return { open, ready: open.filter(approved), waiting: open.filter((rt) => !approved(rt)) };
}

export function computeNow(t: DeliveryTask, f: TaskFacts, ctx: TaskContext): NowState {
  const p = phaseLabels[t.phase];
  const timing = t.phaseTimings.find((x) => x.phase === t.phase);
  const startedRun = running(timing?.startedAt ?? null);
  const base = { footer: null as NowFooter | null, body: null as string | null };

  if (f.isDone) {
    return {
      ...base,
      tone: "green",
      label: "Done",
      since: t.completedAt ? `closed ${formatTimeShort(t.completedAt)}` : null,
      duration: null,
      headline: "Done",
      body: t.completedAt
        ? `The task was closed on ${new Date(t.completedAt).toLocaleString()}. Request changes can still start it over with a Full rework.`
        : "The task is closed. Request changes can still start it over with a Full rework.",
    };
  }
  if (f.handingOver) {
    return t.jiraHandover?.qaSkipped
      ? {
          ...base,
          tone: "blue",
          label: `${p} · handing over to release`,
          ...startedRun,
          headline: "Handing over to release",
          body: "The review is approved and this task skips QA. Migration config is worked out from the pull requests, Notes for QA says QA was skipped; the task closes once they are on the Jira issue. Stop cancels it, writing nothing.",
        }
      : {
          ...base,
          tone: "blue",
          label: `${p} · handing over to QA`,
          ...startedRun,
          headline: "Handing over to QA",
          body: "The review is approved. Notes for QA and Migration config are worked out from the ticket and the pull requests; the task moves to QA once they are on the Jira issue. Stop cancels it, writing nothing.",
        };
  }
  if (f.handoverFailed) {
    return {
      ...base,
      tone: "red",
      label: `${p} · hand-over failed`,
      since: null,
      duration: null,
      headline: "Nothing reached Jira",
      body: `${t.jiraHandover?.error ?? "The QA hand-over failed."} The approval stands — the task is still in ${p}. Retry the hand-over, or fill the fields in by hand.`,
    };
  }
  if (f.preparing) {
    return {
      ...base,
      tone: "blue",
      label: `${p} · preparing`,
      ...running(t.preparingSince),
      headline: `Preparing ${p}…`,
      body: "Start accepted. The portal is reading Jira and preparing the workspaces; the agent session starts once they are ready. Stop cancels it.",
    };
  }
  if (t.queued) {
    return {
      ...base,
      tone: "gray",
      label: `${p} · queued`,
      ...running(t.queuedAt),
      headline: t.queueHold ? "Queued, not started" : "Queued for a free session slot",
      body: t.queueHold ?? "The phase starts by itself as soon as a session slot frees up.",
    };
  }
  if (f.isRunning) {
    const run = t.externalRun;
    const idle = t.lastActivityAt ?? t.updatedAt;
    const idleFooter: NowFooter | null = idle
      ? { kind: "idle", strong: `Last output ${formatDuration(idle, new Date().toISOString()) ?? "0s"} ago`, text: "— the watchdog restarts a session that stays silent too long." }
      : null;
    if (run && run.state === "PENDING") {
      return {
        ...base,
        tone: "gray",
        label: `${p} · queued for an agent`,
        ...startedRun,
        headline: `Queued for ${run.requiredAgent ?? "an external agent"} — nobody has taken it yet`,
        body: "It runs on the agent's own machine once taken, and its pull request comes from the agent owner's GitHub account.",
      };
    }
    if (run && run.state === "CLAIMED") {
      const who = run.agent ?? "An external agent";
      const what =
        run.kind === "REVIEW_REWORK" ? (run.source === "CI" ? "fixing the build" : "working on the review comments") : run.kind === "IMPLEMENT" ? "implementing" : `running ${p}`;
      return {
        ...base,
        tone: "blue",
        label: `${p} · ${who}`,
        ...startedRun,
        headline: `${who} is ${what} on its own machine`,
        body: `${run.attempt > 1 ? `Attempt ${run.attempt}. ` : ""}What the agent sends back shows in Phase output.`,
      };
    }
    if (isQaPhase(t.phase)) {
      return {
        ...base,
        tone: "blue",
        label: `${p} · QA rework`,
        ...startedRun,
        headline: "A QA rework is running on the open pull request",
        body: "Its commits go to the same branch. What the session does shows in Phase output.",
        footer: idleFooter,
      };
    }
    return {
      ...base,
      tone: "blue",
      label: `${p} · running`,
      ...startedRun,
      headline: `${p} is running on this server`,
      body: "What the agent does shows in Phase output, live.",
      footer: idleFooter,
    };
  }
  if (f.canForceApprove) {
    return {
      ...base,
      tone: "red",
      label: `${p} · failed`,
      since: null,
      duration: null,
      headline: `${p} failed, but its work is there`,
      body: "Every repository has a pull request or its implement.md, so it can be approved anyway. Why it failed is at the end of Phase output.",
    };
  }
  if (t.phaseStatus === "FAILED") {
    return {
      ...base,
      tone: "red",
      label: `${p} · failed`,
      since: null,
      duration: null,
      headline: `${p} failed`,
      body: "Why is at the end of Phase output. Retry & continue resumes where it stopped and keeps the committed work; Request changes reworks it with your comment.",
    };
  }
  if (isQaPhase(t.phase)) return qaNow(t, f, p);
  if (f.canAdvance) {
    if (t.phase === "REVIEW") {
      const { open, ready, waiting } = reviewProgress(t, ctx.approvalThreshold);
      const toQa = ctx.qa && t.phases.some(isQaPhase);
      if (waiting.length > 0) {
        const first = waiting[0];
        return {
          ...base,
          tone: "gray",
          label: "Review · waiting on reviewers",
          since: timing?.completedAt ? `ready since ${formatTimeShort(timing.completedAt)}` : null,
          duration: null,
          headline: `Waiting on reviewers: ${ready.length} of ${open.length} pull request${open.length === 1 ? "" : "s"} approved`,
          body: `The task moves on by itself once every pull request has ${ctx.approvalThreshold} approval${ctx.approvalThreshold === 1 ? "" : "s"}, at least one of them from a person. ${toQa ? "Approve & hand to QA" : "Approve & close"} moves it now.`,
          footer: {
            kind: "waiting",
            strong: "Waiting on reviewers",
            text: `— ${prLabel(first.prUrl ?? "")} has ${first.approvalCount} of ${ctx.approvalThreshold} approvals (${first.humanApprovalCount} human).`,
          },
        };
      }
      return {
        ...base,
        tone: "amber",
        label: "Review · your turn",
        since: timing?.completedAt ? `ready since ${formatTimeShort(timing.completedAt)}` : null,
        duration: null,
        headline: "The review is done — your turn",
        body: toQa
          ? "review.md is open below. Approve & hand to QA writes Notes for QA to Jira and moves the task to QA."
          : "review.md is open below. Approve & close finishes the task.",
      };
    }
    const nextLabel = phaseLabels[f.next];
    const nextFooter: NowFooter | null =
      f.next !== "DONE" && !isQaPhase(f.next)
        ? { kind: "next", strong: "Next:", text: `${nextLabel} runs ${whereItRuns(t, f.next, ctx)}`, canChange: ctx.canAssignExecutors }
        : null;
    if (t.phase === "RESEARCH" && t.researchConflicts) {
      const c = t.researchConflicts;
      const when = new Date(c.askedAt).toLocaleString();
      const asked =
        c.posted && c.askedInSlack
          ? `Asked ${c.asked ?? "on the issue"} in Jira and in the task's Slack channel on ${when}. `
          : c.posted
            ? `Asked ${c.asked ?? "on the issue"} in Jira on ${when}. `
            : c.askedInSlack
              ? `Asked in the task's Slack channel on ${when}. `
              : "";
      return {
        tone: "amber",
        label: "Research · your turn",
        since: timing?.completedAt ? `ready since ${formatTimeShort(timing.completedAt)}` : null,
        duration: null,
        headline: `Research found ${c.conflicts.length === 1 ? "a conflict" : `${c.conflicts.length} conflicts`} between the task's sources`,
        body: `${asked}The autopilot waits for you: approve once they are settled, or ask for changes.`,
        list: c.conflicts,
        answer: c.answer ? { by: c.answeredBy ?? null, at: c.answeredAt ?? null, text: c.answer } : undefined,
        footer: nextFooter,
      };
    }
    return {
      tone: "amber",
      label: `${p} · your turn`,
      since: timing?.completedAt ? `ready since ${formatTimeShort(timing.completedAt)}` : null,
      duration: timing?.startedAt && timing.completedAt ? `${formatDuration(timing.startedAt, timing.completedAt)} run` : null,
      headline: `${p} is ready for your review`,
      body: `${documentName(t, ctx)} is open below. ${f.next === "DONE" ? "Approve to finish the task" : `Approve to start ${nextLabel}`}, or ask for changes.`,
      footer: nextFooter,
    };
  }
  // Not started yet.
  if (t.phase === "REVIEW" && t.reviewByAgent) {
    return {
      ...base,
      tone: "gray",
      label: "Review · the agent's turn",
      since: null,
      duration: null,
      headline: "Review follows the agent that ran Implement",
      body: "That agent picks the review up on its own machine — there is nothing to start here.",
    };
  }
  if (f.noRepos) {
    return {
      ...base,
      tone: "amber",
      label: `${p} · your turn`,
      since: null,
      duration: null,
      headline: "Pick the repositories first",
      body: "Nothing can run without at least one. Set repositories picks them and starts the phase; Affected Projects on the Jira issue and a sync do it too.",
    };
  }
  return {
    ...base,
    tone: "amber",
    label: `${p} · your turn`,
    since: null,
    duration: null,
    headline: `Ready to start ${p}`,
    body: `Start runs it ${whereItRuns(t, t.phase, ctx)}.${f.anythingStarted ? "" : " What it reads is on the Sources tab."}${t.autopilot ? " Autopilot is on: the next phases follow by themselves, up to QA." : ""}`,
  };
}

function qaNow(t: DeliveryTask, f: TaskFacts, p: string): NowState {
  const base = { footer: null as NowFooter | null, body: null as string | null, list: undefined };
  const on = t.testServer ? ` on ${t.testServer}` : "";
  const verdictHere = t.qaAgentResolutionPhase === t.phase ? t.qaAgentResolution : null;
  const working = t.qaAgentWorking?.phase === t.phase ? t.qaAgentWorking : null;
  const clarification = f.latestClarification;
  if (t.phase === "PREPARATION" && !f.qaStarted) {
    if (working) {
      return {
        ...base,
        tone: "blue",
        label: "Preparation · QA agent",
        ...running(t.qaAgentTakenAt),
        headline: `${working.agent} is deploying the task`,
        body: `${working.note ? `${working.note.replace(/\.+$/, "")}. ` : ""}Nothing is locked — a person can still act on the task.`,
      };
    }
    return {
      ...base,
      tone: t.canActOnQa ? "amber" : "gray",
      label: t.canActOnQa ? "Preparation · QA's turn" : "Preparation · waiting for QA",
      since: null,
      duration: null,
      headline: "Ready for QA",
      body: `${t.tracker === "JIRA" ? "Notes for QA are on the Jira issue. " : ""}${
        t.canActOnQa
          ? "Start QA deploys it to a test server, or records that you deploy it yourself."
          : "Start QA is for the QA role — or add the dev-testing label to the issue to do it yourself."
      }`,
    };
  }
  if (verdictHere === "NEED_CLARIFICATION" && clarification && !clarification.answeredAt) {
    return {
      ...base,
      tone: "gray",
      label: `${p} · waiting for an answer`,
      ...running(clarification.askedAt),
      headline: "The QA agent asked a question in Jira",
      body: `“${clarification.question}” The first human comment on the issue sends the task back to the agent.`,
    };
  }
  if (t.qaHandedOverAt) {
    return {
      ...base,
      tone: "blue",
      label: `${p} · with people`,
      ...running(t.qaHandedOverAt),
      headline: `${t.qaTester ? `${t.qaTester} is` : "People are"} testing${on}`,
      body: `The QA agent handed the task to people${t.qaAgentResolutionPhase ? ` on ${phaseLabels[t.qaAgentResolutionPhase]}` : ""}. ${t.qaCloseOnJiraStatus ? `It closes itself when Jira reaches ${t.qaCloseOnJiraStatus}; Approve & close closes it now.` : "The project names no done status, so it does not close by itself: Approve & close closes it."}`,
    };
  }
  if (working?.silentMinutes != null) {
    const note = working.note ? `: “${working.note.replace(/\.+$/, "")}”` : "";
    return {
      ...base,
      tone: "amber",
      label: `${p} · QA agent silent`,
      ...running(t.qaAgentTakenAt),
      headline: `${working.agent} has been silent for ${minutesText(working.silentMinutes)}${on}`,
      body: `Last heard at ${formatTimeShort(working.lastHeardAt)}${note}. After ${minutesText(working.silenceThresholdMinutes ?? working.silentMinutes)} without a heartbeat the card stops saying it is testing. Check on the agent, or test it yourself: approve or ask for changes as usual.`,
    };
  }
  if (working) {
    return {
      ...base,
      tone: "blue",
      label: `${p} · QA agent`,
      ...running(t.qaAgentTakenAt),
      headline: `${working.agent} is testing${on}`,
      body: `${working.note ? `${working.note.replace(/\.+$/, "")}. ` : ""}It reports passed, failed, needs a human, or asks in Jira. Nothing is locked — a person can still approve or ask for changes.`,
    };
  }
  if (verdictHere === "PASSED") {
    return {
      ...base,
      tone: "amber",
      label: `${p} · your turn`,
      since: t.qaAgentResolutionAt ? `since ${formatTimeShort(t.qaAgentResolutionAt)}` : null,
      duration: null,
      headline: "The QA agent passed the task",
      body: "Its report is in Documents. Approve & close finishes the task.",
    };
  }
  if (verdictHere === "FAILED") {
    return {
      ...base,
      tone: "red",
      label: `${p} · bugs found`,
      since: t.qaAgentResolutionAt ? `since ${formatTimeShort(t.qaAgentResolutionAt)}` : null,
      duration: null,
      headline: "The QA agent found problems",
      body: "Its report is in Documents; the bugs and their AI fixes are on the Bugs tab.",
    };
  }
  const started = t.phaseTimings.find((x) => x.phase === "PREPARATION")?.startedAt ?? null;
  return {
    ...base,
    tone: "blue",
    label: `${p} · testing`,
    ...running(started),
    headline: `QA is testing${on}`,
    body: t.canActOnQa ? "Approve & close finishes the task once QA is done." : "QA approves the task once testing is done.",
  };
}

// ------------------------------------------------------------------------------------------------- Needs attention

export type AttentionTone = "red" | "amber" | "gray";
export type AttentionIcon = "merge" | "build" | "chat" | "warning" | "key" | "jira" | "repo" | "question" | "server" | "issue";

export type AttentionAction =
  | { kind: "button"; label: string; id: "runAsMe" | "setRepos" | "openGuardrail" | "startQa"; disabledReason?: string | null }
  | { kind: "button"; label: string; id: "resolveConflicts"; repo: string; disabledReason?: string | null }
  | { kind: "link"; label: string; href: string };

export interface AttentionItem {
  key: string;
  tone: AttentionTone;
  icon: AttentionIcon;
  title: string;
  detail?: string;
  action?: AttentionAction;
}

const TONE_ORDER: Record<AttentionTone, number> = { red: 0, amber: 1, gray: 2 };

/**
 * Whether [me] may run the task under their own GitHub token: not its owner already, and either it has no owner or they may
 * hand it over (its owner, a manager, the project's manager) — the server refuses anybody else.
 */
export function mayRunAsMe(t: DeliveryTask, me: string | null | undefined): boolean {
  if (!me || me === t.githubOwnerEmail) return false;
  return !t.githubOwnerEmail || t.mayHandOver === true;
}

/**
 * Every banner and warning the old page scattered, as rows of one kind: a tone, a sentence, at most one action. Red
 * blocks, amber wants a look, gray is for the record; a row goes away by itself once its condition does.
 */
export function computeAttention(t: DeliveryTask, f: TaskFacts, ctx: TaskContext, jiraHref: (key: string) => string | undefined): AttentionItem[] {
  const items: AttentionItem[] = [];
  const runAsMe = mayRunAsMe(t, ctx.me) ? ({ kind: "button", label: "Run as me", id: "runAsMe" } as const) : undefined;
  const openPrs = t.repoTargets.filter((rt) => rt.prUrl && rt.prState !== "MERGED" && rt.prState !== "CLOSED");

  // The Now card already says "pick the repositories first" for a phase that has not started.
  const nowSaysPickRepos = f.noRepos && t.phaseStatus === "PENDING" && !(t.phase === "REVIEW" && t.reviewByAgent);
  if (f.noRepos && !f.isDone && !nowSaysPickRepos) {
    items.push({
      key: "no-repos",
      tone: "red",
      icon: "repo",
      title: "No repositories on this task",
      detail: "Nothing can run without one — starting a phase, autopilot, QA and change requests are off.",
      action: { kind: "button", label: "Set repositories", id: "setRepos" },
    });
  }
  if (t.githubTokenError) {
    const ago = t.githubTokenErrorAt ? ` ${checkedAgo(t.githubTokenErrorAt)}` : "";
    items.push({ key: "token-refused", tone: "red", icon: "key", title: `GitHub refused this task's token${ago}`, detail: t.githubTokenError, action: runAsMe });
  }
  if (t.researchConflicts && !t.researchConflicts.posted && !t.researchConflicts.askedInSlack) {
    items.push({
      key: "research-not-asked",
      tone: "red",
      icon: "question",
      title: "Could not ask about the conflicts — tell them",
      detail: t.researchConflicts.jiraError ?? "The question about the conflicts reached neither the Jira issue nor the task's Slack channel.",
    });
  }
  const clarification = f.latestClarification;
  if (clarification && !clarification.posted && !clarification.answeredAt) {
    items.push({ key: "qa-question-not-posted", tone: "red", icon: "question", title: "The QA agent's question is not on the Jira issue — tell them", detail: `“${clarification.question}”` });
  }
  for (const rt of openPrs) {
    const pr = prLabel(rt.prUrl ?? "");
    if (rt.prConflicts === true) {
      items.push({
        key: `conflicts-${rt.repo}`,
        tone: "red",
        icon: "merge",
        title: `${pr} has merge conflicts with ${ctx.baseBranch ?? "its base branch"}`,
        detail: `An agent session merges ${ctx.baseBranch ?? "the base branch"} in — the base wins every conflict.`,
        action: { kind: "button", label: "Resolve conflicts", id: "resolveConflicts", repo: rt.repo, disabledReason: f.mergeBlockedReason },
      });
    }
    if (rt.prCiState === "FAILURE") {
      items.push({ key: `build-${rt.repo}`, tone: "red", icon: "build", title: `The build failed on ${pr}`, detail: rt.repo, action: { kind: "link", label: "Open checks", href: `${rt.prUrl}/checks` } });
    }
  }

  if (f.needsAttentionForIssue && f.primaryLink) {
    items.push({
      key: "issue-gone",
      tone: "amber",
      icon: "issue",
      title: `GitHub issue ${f.primaryLink.externalId} was ${f.primaryLink.state === "CLOSED" ? "closed" : "deleted"}`,
      detail: "…while this task runs — decide whether the work goes on, or stop the task.",
    });
  }
  if (t.jiraAheadStatus) {
    const p = phaseLabels[t.phase];
    items.push({
      key: "jira-ahead",
      tone: "amber",
      icon: "jira",
      title: `Jira is already at “${t.jiraAheadStatus}”`,
      detail: `The portal is still on ${p}. ${
        t.phaseStatus === "WAITING_APPROVAL"
          ? `Approve ${p} to move the task on.`
          : f.canForceApprove
            ? "This phase failed but its work is done — Approve anyway moves the task on."
            : t.autopilot
              ? "Autopilot moves it on as soon as the phase finishes."
              : `The portal moves on once ${p} finishes and is approved.`
      }`,
    });
  }
  if (t.jiraTransitionError) {
    // A task with no Jira issue of its own moves the one linked to it as the same work.
    const key = t.tracker === "JIRA" ? t.issueKey : (t.links.find((l) => l.provider === "JIRA")?.externalId ?? t.issueKey);
    const href = jiraHref(key);
    items.push({
      key: "jira-transition",
      tone: "amber",
      icon: "jira",
      title: "Jira could not be moved",
      detail: t.jiraTransitionError,
      action: href ? { kind: "link", label: "Open in Jira", href } : undefined,
    });
  }
  if (t.reworkWarning) {
    items.push({ key: "rework-warning", tone: "amber", icon: "warning", title: "Rework requested without a reason", detail: t.reworkWarning });
  }
  if (f.hasGuardrailWarning && !f.isDone) {
    items.push({
      key: "guardrail",
      tone: "amber",
      icon: "warning",
      title: "PR size guardrail: plan.md has a Decomposition section",
      detail: "The plan suggests splitting the work — check it before Implement.",
      action: { kind: "button", label: "Open the section", id: "openGuardrail" },
    });
  }
  if (!t.githubTokenOwner && !t.githubTokenError && !f.isDone && !f.anyPr) {
    items.push({
      key: "shared-token",
      tone: "amber",
      icon: "key",
      title: "GitHub work will run on the shared token",
      detail: t.githubOwnerEmail
        ? `${t.githubOwnerEmail} has no GitHub token saved — fix it before Implement opens the pull request.`
        : "Nobody owns the task — fix it before Implement opens the pull request.",
      action: runAsMe,
    });
  }
  for (const rt of openPrs) {
    const pr = prLabel(rt.prUrl ?? "");
    if ((rt.prUnresolvedThreads ?? 0) > 0) {
      const n = rt.prUnresolvedThreads ?? 0;
      items.push({
        key: `threads-${rt.repo}`,
        tone: "amber",
        icon: "chat",
        title: `${n} unresolved review thread${n === 1 ? "" : "s"}`,
        detail: `On ${pr} — outdated and bot threads count too.`,
        action: { kind: "link", label: "Open threads", href: rt.prUrl ?? "#" },
      });
    }
    if (rt.approvalCount >= ctx.approvalThreshold && rt.humanApprovalCount === 0) {
      items.push({ key: `human-${rt.repo}`, tone: "amber", icon: "chat", title: `${pr} waits for a human approval`, detail: "Bot approvals do not release the task." });
    }
  }
  if (isQaPhase(t.phase) && t.qaAutoDeployStatus) {
    if (t.qaAutoDeployStatus === "REQUESTED") {
      items.push({ key: "auto-deploy", tone: "gray", icon: "server", title: "Autopilot requested the QA deploy", detail: t.qaAutoDeployNote ?? undefined });
    } else {
      items.push({
        key: "auto-deploy",
        tone: "amber",
        icon: "server",
        title: t.qaAutoDeployStatus === "SKIPPED" ? "Autopilot did not deploy to QA" : "Autopilot could not deploy to QA",
        detail: t.qaAutoDeployNote ?? undefined,
        // Once QA has started that button is gone, so the row would point at nothing.
        action: f.qaStarted ? undefined : { kind: "button", label: "Start QA", id: "startQa", disabledReason: t.canActOnQa ? null : CANNOT_ACT_ON_QA_REASON },
      });
    }
  }
  return items.map((item) => ({ ...item, action: refused(item.action, t.actionRefusal) })).sort((a, b) => TONE_ORDER[a.tone] - TONE_ORDER[b.tone]);
}

/** [action], inert with [refusal] while you may not act on the task — the server's rule. A link and a look at the plan stay. */
function refused(action: AttentionAction | undefined, refusal: string | null | undefined): AttentionAction | undefined {
  if (!action || !refusal || action.kind === "link" || action.id === "openGuardrail") return action;
  return { ...action, disabledReason: refusal };
}

// --------------------------------------------------------------------------------------------------------- Actions

export type ActionId =
  | "start"
  | "setRepos"
  | "startQa"
  | "stop"
  | "retry"
  | "approveRun"
  | "approveOnly"
  | "approveReview"
  | "retryHandover"
  | "fillByHand"
  | "approveClose"
  | "approveAnyway"
  | "approveAnywayRun"
  | "approveAnywayOnly"
  | "requestChanges"
  | "startOver"
  | "duplicateOf"
  | "closeAsDone"
  | "delete";

export interface TaskAction {
  id: ActionId;
  label: string;
  /** go — approve (green); run — start (blue); danger — stop and delete; plain — the rest. */
  tone: "go" | "run" | "danger" | "plain";
  /** Visible but inert, with this as its reason: a button the person may not press. */
  disabledReason?: string | null;
  hint?: string;
  /** A split: the button opens these instead of acting itself. */
  items?: TaskAction[];
}

export interface TaskActions {
  /** The one main button: rightmost on a computer, the widest in the phone's bar. */
  primary: TaskAction | null;
  secondary: TaskAction[];
  /** ⋯ — what is rarely needed now. Delete is always last. */
  menu: TaskAction[];
}

/**
 * The header's buttons for the task's state: one main one, the secondary ones, and ⋯. A button that would do nothing now
 * is not shown; one the person may not press is shown inert with the reason — every one of them while the server says you
 * may not act on the task ([DeliveryTask.actionRefusal]), but Close as done, which follows the project's own matrix.
 */
export function computeActions(t: DeliveryTask, f: TaskFacts, ctx: TaskContext): TaskActions {
  const actions = buttonsOf(t, f, ctx);
  const refusal = t.actionRefusal;
  if (!refusal) return actions;
  const inert = (a: TaskAction): TaskAction => (a.id === "closeAsDone" ? a : { ...a, disabledReason: refusal, items: a.items?.map(inert) });
  return { primary: actions.primary && inert(actions.primary), secondary: actions.secondary.map(inert), menu: actions.menu.map(inert) };
}

function buttonsOf(t: DeliveryTask, f: TaskFacts, ctx: TaskContext): TaskActions {
  const p = phaseLabels[t.phase];
  const nextLabel = phaseLabels[f.next];
  const qaPhase = isQaPhase(t.phase);
  const repoReason = f.noRepos ? NO_REPOS_REASON : null;
  let primary: TaskAction | null = null;
  const secondary: TaskAction[] = [];
  const menu: TaskAction[] = [];

  if (!f.isDone) {
    if (f.isRunning) {
      secondary.push({ id: "stop", label: "Stop", tone: "danger", hint: f.handingOver ? "Cancel the hand-over — nothing is written to Jira." : "Stop the session; the phase becomes Failed." });
      // Not while a start is being prepared: the portal refuses a second start then, and Stop is what cancels it.
      if (!f.preparing && !f.handingOver) {
        menu.push({
          id: "retry",
          label: qaPhase ? "Retry QA rework" : "Retry & continue",
          tone: "plain",
          disabledReason: repoReason,
          hint: qaPhase ? "Re-run the QA rework on the open PR." : "Resume this phase from where it stopped, keeping committed work.",
        });
      }
    } else if (f.handoverFailed) {
      primary = {
        id: "retryHandover",
        label: "Retry hand-over",
        tone: "go",
        hint: t.jiraHandover?.qaSkipped
          ? "Work out Migration config again and write it to Jira; Notes for QA says QA was skipped."
          : "Work out Notes for QA and Migration config again and write them to Jira.",
      };
      secondary.push({ id: "fillByHand", label: "Fill in by hand", tone: "plain" });
    } else if (f.canForceApprove) {
      primary = { id: "retry", label: "Retry & continue", tone: "run", disabledReason: repoReason, hint: "Resume this phase from where it stopped, keeping committed work." };
      secondary.push({
        id: "approveAnyway",
        label: "Approve anyway",
        tone: "plain",
        items: [
          { id: "approveAnywayRun", label: `Approve anyway & run ${nextLabel}`, tone: "plain" },
          { id: "approveAnywayOnly", label: "Approve anyway only", tone: "plain" },
        ],
      });
    } else if (t.phaseStatus === "FAILED") {
      primary = {
        id: "retry",
        label: qaPhase ? "Retry QA rework" : "Retry & continue",
        tone: "run",
        disabledReason: repoReason,
        hint: qaPhase ? "Re-run the QA rework on the open PR (your last Change Request, else the latest Jira comments)." : "Resume this phase from where it stopped, keeping committed work.",
      };
      if (!qaPhase && !(t.phase === "REVIEW" && t.reviewByAgent)) {
        menu.push({ id: "startOver", label: `Start ${p} over`, tone: "plain", disabledReason: repoReason, hint: `Run ${p} again from the beginning.` });
      }
    } else if (qaPhase) {
      if (t.phase === "PREPARATION" && !f.qaStarted && ctx.qa) {
        primary = { id: "startQa", label: "Start QA", tone: "run", disabledReason: repoReason ?? (t.canActOnQa ? null : CANNOT_ACT_ON_QA_REASON) };
      } else if (f.canAdvance) {
        const close: TaskAction = { id: "approveClose", label: "Approve & close", tone: "go", disabledReason: t.canActOnQa ? null : CANNOT_ACT_ON_QA_REASON, hint: "QA is finished — close the task." };
        // While a QA agent works the approval is a person's override, not the expected next step.
        if (t.qaAgentWorking?.phase === t.phase && !t.qaHandedOverAt) secondary.push({ ...close, tone: "plain" });
        else primary = close;
      }
    } else if (f.canAdvance) {
      if (t.phase === "REVIEW") {
        const toQa = ctx.qa && t.phases.some(isQaPhase);
        primary = {
          id: "approveReview",
          label: toQa ? "Approve & hand to QA" : "Approve & close",
          tone: "go",
          hint: toQa
            ? "The portal works out Notes for QA and Migration config, writes them to the Jira issue, then moves the task to QA."
            : "Approve the review. The task has no QA phases, so it closes and the issue moves to the done status.",
        };
      } else if (f.next !== "DONE" && !isQaPhase(f.next)) {
        primary = { id: "approveRun", label: `Approve & run ${nextLabel}`, tone: "go" };
        secondary.push({ id: "approveOnly", label: "Approve only", tone: "plain", hint: `Approve ${p}; ${nextLabel} waits for Start.` });
      } else {
        // Nothing that follows runs an agent session — QA is people's, DONE is the end: one button, nothing to run.
        primary = { id: "approveOnly", label: f.next === "DONE" ? "Approve & finish" : "Approve", tone: "go" };
      }
    } else if (f.canStart && !(t.phase === "REVIEW" && t.reviewByAgent)) {
      primary = f.noRepos
        ? { id: "setRepos", label: "Set repositories", tone: "run", hint: "Pick the repositories first — then the phase starts." }
        : { id: "start", label: `Start ${p}`, tone: "run" };
    }
  }

  // Request changes: a Full rework can start the task over from any moment, so it is never taken away — while a phase
  // runs it waits in ⋯, and it is left out only before anything has run, when there is nothing to change.
  if (f.anythingStarted || f.isDone) {
    const changes: TaskAction = { id: "requestChanges", label: "Request changes", tone: "plain", disabledReason: repoReason, hint: "Send feedback and re-run, or start over with a Full rework." };
    if (f.isRunning && !qaPhase) menu.unshift(changes);
    // While a QA rework runs, Stop stays first: the phone's bar shows only the first secondary button.
    else if (f.isRunning) secondary.push(changes);
    else secondary.unshift(changes);
  }
  // Whether you may is the project's rule, worked out by the server: the menu offers it only to those it lets.
  if (!f.isDone && t.canClose) menu.push({ id: "closeAsDone", label: "Close as done…", tone: "plain", hint: "End the task now, at this phase: it goes to Done." });
  if (f.canDuplicateOf) menu.push({ id: "duplicateOf", label: "Duplicate of…", tone: "plain", hint: "Fold this task into another that already does the work, and delete this one." });
  menu.push({ id: "delete", label: "Delete task", tone: "danger" });
  return { primary, secondary, menu };
}
