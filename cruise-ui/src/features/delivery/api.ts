import { apiClient } from "@/shared/api/client";

export type DeliveryPhase =
  | "RESEARCH"
  | "DESIGN"
  | "PLAN"
  | "IMPLEMENT"
  | "REVIEW"
  | "PREPARATION"
  | "TESTING"
  | "TEST_RESULT"
  | "DONE";

/** Why a task's log was replaced whole, and so archived. */
export type LogArchiveReason = "PHASE_MOVED_ON" | "PHASE_STARTED" | "PHASES_CHANGED" | "FULL_REWORK";

/** A log the task's log replaced: whose phase it was, why it went, when, and how many characters it holds. */
export interface ArchivedLogSummary {
  id: string;
  phase: DeliveryPhase;
  epoch: number;
  reason: LogArchiveReason;
  length: number;
  archivedAt: string;
}

/** One archived log, whole. */
export interface ArchivedLog extends ArchivedLogSummary {
  log: string;
}

/**
 * A read of a task's session log: `log` starts at character `from` of a log `length` characters long, replaced whole
 * `epoch` times. `length` counts the portal's characters, not this string's: it is handed back as it came.
 */
export interface TaskLogRead {
  log: string;
  from: number;
  length: number;
  epoch: number;
}

/** What an external QA agent may report on a QA phase. */
export type QaAgentVerdict = "PASSED" | "FAILED" | "NEED_HUMAN" | "NEED_CLARIFICATION";

/** NEED_CLARIFICATION: the conflicts the task's current Research named between its sources, and whether Jira was asked. */
export interface ResearchConflictsInfo {
  conflicts: string[];
  /** `local`, or the external agent's name. */
  foundBy: string;
  askedAt: string;
  /** Whom the Jira comment asked — "the assignee (Name)", "the reporter"; null when nobody could be mentioned. */
  asked: string | null;
  posted: boolean;
  jiraError: string | null;
  /** The question stands in the task's Slack channel too, where a reply in its thread answers it. */
  askedInSlack?: boolean;
  /** The answer given in Slack, who gave it (their email, else their name) and when; null while there is none. */
  answer?: string | null;
  answeredBy?: string | null;
  answeredAt?: string | null;
}

/** A QA hand-over field left as a person wrote it on the Jira issue, and Cruise's own text for it. */
export interface HandoverKeptView {
  field: "QA_NOTES" | "MIGRATION_CONFIG";
  label: string;
  text: string;
}

/** Why Cruise stopped a task and waits for a person: a flag nobody settled yet. */
export interface NeedsHumanView {
  id: string;
  reason: "REVIEW_ROUND_LIMIT" | "PR_GROWTH" | "PLAN_CONFLICT" | "AGENT_ASKED" | "QA_AGENT_SILENT";
  /** The reason in words: "Review round limit reached". */
  title: string;
  detail: string;
  repo?: string | null;
  prNumber?: number | null;
  /** Who or what raised it: a check's name, or the agent's. */
  raisedBy: string;
  raisedAt: string | null;
}

/** A QA agent at work on a QA phase, as its heartbeat says: who, on which phase, last heard when, and its short note. */
export interface QaAgentWorkingInfo {
  agent: string;
  phase: DeliveryPhase;
  lastHeardAt: string;
  note: string | null;
  /** Whole minutes the agent has been silent, once past the project's threshold; null while it is heard from. */
  silentMinutes?: number | null;
  /** The project's threshold, `delivery.qa-agent-silence-minutes`. */
  silenceThresholdMinutes?: number | null;
}

/** A QA agent's question on the card: the round, what was asked, whether and by whom it was answered. */
export interface QaClarificationView {
  round: number;
  phase: DeliveryPhase;
  question: string;
  askedAt: string;
  answeredAt: string | null;
  answeredBy: string | null;
  /** False when the question never reached the Jira issue. */
  posted: boolean;
}
export type PhaseStatus = "PENDING" | "RUNNING" | "WAITING_APPROVAL" | "COMPLETED" | "FAILED";

export type PhaseGroupKey = "ANALYSIS" | "DEVELOPMENT" | "QA";

/** One stage of the pipeline, as the server defines it — the UI keeps no copy of the grouping. */
export interface PhaseGroupInfo {
  group: PhaseGroupKey;
  label: string;
  phases: DeliveryPhase[];
}

/** A task made in Cruise: no Jira issue behind it. */
export interface CreateCruiseTaskRequest {
  title: string;
  description?: string;
  /** Picks the phases as a Jira issue's type does; Task when none. */
  issueType?: string;
  /** The project's repositories it works in. */
  repos: string[];
  /** Tested by the developer: the task gets no QA phases. */
  devTested: boolean;
  /** Start the first phase at once. */
  start: boolean;
}

/**
 * One tracker item linked to a task besides — or as — the one it was made from: a GitHub issue ("acme/core#123") or a
 * Jira issue ("ACME-1502"). Oldest first; a task has exactly one `primary` link, the item it was made from.
 */
export interface TaskLink {
  id: string;
  provider: "JIRA" | "GITHUB";
  externalId: string;
  url: string | null;
  /** The item the task was made from. A GITHUB task has exactly one primary link, its issue. */
  primary: boolean;
  state: "OPEN" | "CLOSED" | "GONE";
}

export interface DeliveryTask {
  id: string;
  issueKey: string;
  summary: string | null;
  issueType: string | null;
  phase: DeliveryPhase;
  phaseStatus: PhaseStatus;
  phases: DeliveryPhase[];
  source: "JIRA" | "SLACK" | "CRUISE" | "GITHUB";
  /**
   * Where the task reports its progress: its Jira issue, GITHUB — its GitHub issue — or NONE — a task made in
   * Cruise, with no Jira issue.
   */
  tracker: "JIRA" | "NONE" | "GITHUB";
  /** The text of a task made in Cruise; null for a Jira task, whose text is in Jira. */
  description: string | null;
  startedBy: string | null;
  /** Jira's Assignee (display name) — the task owner shown in the list. */
  assignee: string | null;
  /** The assignee's email when the Jira instance exposes it; usually null on Cloud. */
  assigneeEmail: string | null;
  startedAt: string | null;
  completedAt: string | null;
  createdAt: string | null;
  /** Last time the running session produced output (liveness heartbeat) — null until a phase runs. */
  lastActivityAt: string | null;
  /** Last time the task row changed (any save); fallback liveness signal alongside lastActivityAt. */
  updatedAt: string | null;
  /**
   * When the portal accepted the start it is still preparing — Jira, the workspaces, the documents — on a worker. The
   * task is RUNNING meanwhile, but its session has not started. Null otherwise.
   */
  preparingSince: string | null;
  jiraStatus: string | null;
  /** The issue's Jira labels, mirrored on sync. */
  jiraLabels: string[];
  /**
   * Whether YOU may act on this task's QA phase — Start QA, and Approve — by the QA role or the dev-testing
   * label on the issue. Computed by the server with the rule it enforces, never recomputed here.
   */
  canActOnQa: boolean;
  /** Why the portal could not move the issue; null when Jira is where it expects. */
  jiraTransitionError: string | null;
  /**
   * Why the task's GitHub work is failing on credentials: a PR the owner's token could not open, a push it
   * was refused, a repository it cannot see. Null when nothing is wrong.
   */
  githubTokenError: string | null;
  githubTokenErrorAt: string | null;
  /** Set when the Jira issue is further along than `phase` — the portal moves Jira before it moves itself. */
  jiraAheadStatus: string | null;
  /** The portal user who claimed the task — the first person to drive a phase, or an explicit hand-over. */
  operatorEmail: string | null;
  /** Who the task's GitHub work belongs to: the claimed owner, else the creator, else Jira's assignee. */
  githubOwnerEmail: string | null;
  /** Whose GitHub token the task's work runs under; null means the shared bot token. */
  githubTokenOwner: string | null;
  /**
   * Whether you may hand the task to anybody or clear its owner: its owner, a manager or the project's manager. Anybody else
   * may only run a task nobody owns as themselves.
   */
  mayHandOver?: boolean;
  /**
   * Whether you get Merge on this task's pull requests: the project merges from Cruise, you are its Lead, and the task is
   * between Review approved and Done. Each pull request says why it is not ready (`mergeRefusal`).
   */
  mergeEnabled?: boolean;
  /** How a merge from Cruise merges; null while `mergeEnabled` is false. */
  mergeMethod?: "SQUASH" | "MERGE" | "REBASE" | null;
  /** Whether a merge from Cruise deletes the pull request's branch afterwards. */
  mergeDeletesBranch?: boolean;
  /** Whether you may close the task as done now — computed by the server with the project's rule. */
  canClose?: boolean;
  /**
   * Why you may not act on this task now — every button of it but Close as done — or null when you may: no role in the
   * project, or a Product Owner on a task in Review or past it. The server's rule, never recomputed here.
   */
  actionRefusal?: string | null;
  testServer: string | null;
  testServerUrl: string | null;
  currentRepoIndex: number;
  /** Repositories the rework in flight applies to; null when the run covers all of them. */
  reworkRepos: string[] | null;
  queued: boolean;
  queuedAt: string | null;
  /** Why a queued task does not start — the local-session gate's sentence; null while it only waits for a session slot. */
  queueHold?: string | null;
  autopilot: boolean;
  /** Outcome of the autopilot's QA deploy attempt; null when it never ran. */
  qaAutoDeployStatus: "REQUESTED" | "FAILED" | "SKIPPED" | null;
  /** An external QA agent's verdict; null if none reported. */
  qaAgentResolution: QaAgentVerdict | null;
  qaAgentResolutionAt: string | null;
  /** Which QA phase the verdict was given on — the badge sits under that chip. */
  qaAgentResolutionPhase: DeliveryPhase | null;
  /** The QA agent holding the work, and since when; null while a person is driving it. */
  qaAgentName: string | null;
  qaAgentTakenAt: string | null;
  /**
   * The QA agent its heartbeat says is working on the phase the task is in; null when none was heard on this phase, or
   * since its report on it. Kept in the server's memory only: after a restart it is null until the agent's next heartbeat.
   */
  qaAgentWorking: QaAgentWorkingInfo | null;
  /** When a QA agent handed the task to people; null otherwise. */
  qaHandedOverAt: string | null;
  /** The issue's QA field — who is testing a handed-over task. */
  qaTester: string | null;
  /** The Jira status that closes a handed-over task by itself; null unless handed over. */
  qaCloseOnJiraStatus: string | null;
  /** The QA agent's questions, in round order. */
  qaClarifications: QaClarificationView[];
  /** NEED_CLARIFICATION from Research: the conflicts it named between the task's sources; null outside RESEARCH. */
  researchConflicts: ResearchConflictsInfo | null;
  /** Somebody sent this task to Rework in Jira and said nowhere why; null when nothing is wrong. */
  reworkWarning: string | null;
  /** The QA hand-over approving REVIEW starts — Notes for QA and Migration config; null before the first. */
  jiraHandover: JiraHandoverInfo | null;
  /** Hand-over fields left as a person wrote them on the Jira issue, each with Cruise's version; empty for most tasks. */
  handoverKept?: HandoverKeptView[];
  /** Why Cruise stopped the task and waits for a person; empty for most tasks. */
  needsHuman?: NeedsHumanView[];
  qaAutoDeployNote: string | null;
  /** IMPLEMENT phase is FAILED but effectively complete (>=1 PR, every repo has a PR or its implement.md). */
  approvableDespiteFailure: boolean;
  /** The phases that run with the project's skills for this task: each can be turned on or off until it starts. */
  skillPhases: DeliveryPhase[];
  /**
   * Per phase, the ids of the project's offered skills this task turned off for it — only the phases with some. The phase
   * runs with the project's skills for it but these; they can change until it starts.
   */
  skippedSkills: Partial<Record<DeliveryPhase, string[]>>;
  /** A queued/claimed external-agent execution is doing this task's IMPLEMENT right now. */
  externalImplement: boolean;
  /** The external run to show: what it is doing and who has it. Null when no agent was ever involved. */
  externalRun: ExternalRunInfo | null;
  /** REVIEW is run by the external agent that implemented the task — there is nothing to Start. */
  reviewByAgent: boolean;
  /**
   * The task's own executor per phase: phase name -> "local" | "external" | "external:<agent>". A phase absent follows
   * the global setting (DeliveryConfig.executorDefaults).
   */
  phaseExecutors: Record<string, string>;
  /** Who ran each phase that has run, Research to Review: phase name -> its latest run. */
  phaseRunners: Record<string, PhaseRunnerInfo>;
  repoTargets: RepoTargetInfo[];
  phaseTimings: PhaseTimingInfo[];
  feedbackHistory: FeedbackInfo[];
  insights: InsightInfo[];
  /** Every tracker item linked to this task, oldest first — its primary item (the one it was made from) and any other. */
  links: TaskLink[];
}

/** What a task changes of one phase's skills: at least one of the two. */
export interface PhaseSkillsChange {
  /** The phase runs with its skills, or without them. */
  enabled?: boolean;
  /** The ids of the project's offered skills the task turns off for the phase, replacing those it had; `[]`: none. */
  skipped?: string[];
}

/** One page of the label picker — searched and paged server-side; this Jira has hundreds of labels. */
export interface JiraLabelPage {
  items: string[];
  total: number;
  hasMore: boolean;
  /** Jira could not be read: an empty list means "unknown", not "no labels". */
  failed: boolean;
}

export interface JiraProjectInfo {
  key: string;
  name: string;
}

export interface GitHubMember {
  login: string;
  id: number | null;
  /** Null when GitHub has no avatar for the account — the UI falls back to initials. */
  avatarUrl: string | null;
}

export interface GitHubMemberList {
  members: GitHubMember[];
  /** GitHub could not be read; an empty list then means "unknown", not "nobody". */
  failed: boolean;
  /** The portal's own account — never actually requested as a reviewer. */
  botLogin: string | null;
  /**
   * Why the list is unusable, to be shown verbatim; null when it is fine. Set when the read failed AND when
   * it came back empty — GitHub answers a token that may not see an org's members with 200 and `[]`.
   */
  problem: string | null;
}

export interface RepoTargetInfo {
  repo: string;
  branch: string;
  branchCreated: boolean;
  prUrl: string | null;
  reviewMonitorActive: boolean;
  approvalCount: number;
  /** Of those approvals, how many are not from a configured bot account. The gate needs at least one. */
  humanApprovalCount: number;
  lastReviewCheck: string | null;
  reviewCommentsHandled: number;
  /** Who the portal asked to review this PR, or null if nobody has been asked yet. */
  reviewersRequested: string | null;
  /** Reviewers the external agent recommended for this PR, asked next to the configured ones; null when it named nobody. */
  recommendedReviewers: string | null;
  /** OPEN, MERGED or CLOSED as the portal last read it; null when never read or the read failed. */
  prState: "OPEN" | "MERGED" | "CLOSED" | null;
  /** True when GitHub reports conflicts with the base branch; null while GitHub has not worked it out, or unread. */
  prConflicts: boolean | null;
  /** Review threads nobody has resolved on GitHub, as its merge box counts them; null when unread. */
  prUnresolvedThreads: number | null;
  /** The branch head's CI: SUCCESS, FAILURE, PENDING (running) or NONE (no CI reported); null when unread. */
  prCiState: "SUCCESS" | "FAILURE" | "PENDING" | "NONE" | null;
  /** The review rounds the pull request has had, as the review monitor last counted them; null until counted. */
  prReviewRounds?: number | null;
  /** How many it may have now — the project's limit, again for each time someone let Cruise go on past it. */
  reviewRoundsAllowed?: number | null;
  /** Why this pull request may not be merged from Cruise now; null when it is ready, and whenever the task offers you no merge. */
  mergeRefusal?: string | null;
}

/** One repository's answer to Merge or Merge all: merged, skipped with why, or failed with GitHub's reason. */
export interface PullRequestMergeResult {
  repo: string;
  /** "api #1255". */
  pullRequest: string;
  outcome: "MERGED" | "SKIPPED" | "FAILED";
  /** Why it was skipped or failed — or, for a merged one, what became of its branch. */
  reason: string | null;
}

export interface PullRequestMergeResponse {
  results: PullRequestMergeResult[];
  task: DeliveryTask;
}

/** Close as done: move a Jira task's issue to Done, close the open pull requests, and why — required. */
export interface CloseTaskRequest {
  moveJira: boolean;
  closePullRequests: boolean;
  reason: string;
}

/** What Close as done did, step by step, and what it could not do. */
export interface CloseTaskResponse {
  task: DeliveryTask;
  done: string[];
  warnings: string[];
}

/**
 * Result of a manual refresh of the task's pull requests — approvals and PR Info. `problems` names each read that
 * failed, so a refresh that changed nothing can say why rather than look like a PR nobody has approved.
 */
export interface RefreshPrStatusResult {
  task: DeliveryTask;
  problems: string[];
}

/** What the Bugs tab's Refresh read: the task's bug fixes as they are now, and what could not be read from GitHub. */
export interface RefreshBugFixesResult {
  bugFixes: BugFix[];
  problems: string[];
}

/** What Merge conflicts did: `started` is false when GitHub, asked again, reports no conflicts any more. */
export interface MergeConflictsResult {
  started: boolean;
  message: string;
  task: DeliveryTask;
}

export interface PhaseTimingInfo {
  phase: DeliveryPhase;
  startedAt: string | null;
  completedAt: string | null;
}

export interface FeedbackInfo {
  phase: DeliveryPhase;
  author: string | null;
  comment: string;
  createdAt: string | null;
  /** Repositories this change request applied to; null when it applied to all of them. */
  repos: string[] | null;
}

export interface InsightInfo {
  phase: DeliveryPhase;
  source: string;
  summary: string;
  createdAt: string | null;
}

export interface DeliveryTaskPage {
  items: DeliveryTask[];
  totalElements: number;
  totalPages: number;
  page: number;
}

export interface DeliveryFilterOptions {
  jiraStatuses: string[];
  issueTypes: string[];
  repos: string[];
  groups: PhaseGroupInfo[];
}

/** The external run behind the card's chip. */
export interface ExternalRunInfo {
  /** IMPLEMENT, or REVIEW_REWORK for a rework of review comments. */
  kind: string;
  /** PENDING (queued, nobody took it) | CLAIMED (an agent is working) | COMPLETED | FAILED | ABANDONED. */
  state: string;
  /** The agent that claimed it; null while queued. */
  agent: string | null;
  /** The agent it was assigned to, when a manager named one. */
  requiredAgent: string | null;
  attempt: number;
  /** INITIAL | REQUEST_CHANGES | FULL_REWORK — what the run was asked to do with the work already there. */
  mode: string;
  /** A review round's origin: PR_COMMENTS | OPERATOR | BRIEF | CI; null for a phase run. */
  source: string | null;
}

/** Who ran a phase — its latest run: a session on this server, or an external agent. */
export interface PhaseRunnerInfo {
  /** LOCAL — a session on this server; EXTERNAL — an agent's own machine. */
  executor: "LOCAL" | "EXTERNAL";
  /** The agent that took the run; null for a local run, and while nobody has taken it. */
  agent: string | null;
  /** The agent the run is reserved for; null means whichever agent takes it first. */
  requiredAgent: string | null;
  /** RUNNING | COMPLETED | FAILED | ABANDONED; an agent's run is PENDING until it is taken, then CLAIMED. */
  state: string;
  /** The engine a local run used, by its id (one of [ENGINE]'s); null for an agent's run. */
  engine: string | null;
}

export interface SyncResult {
  created: number;
  skipped: number;
  /** Matched the search but is not the pipeline's to own ([POLICY] in the title, Acceptance Bug). */
  excluded: number;
  total: number;
  /** What the search looked for, so a zero result explains itself. */
  projectKey: string;
  readyStatus: string;
  /** The label the search required (delivery.jira-sync-label), null when no label filter is set. */
  syncLabel: string | null;
  /** Of the issues read, how many were linked to a GitHub task already doing the same work instead of becoming one of their own. */
  linked: number;
  warnings: string[];
}

/** What a GitHub intake run found: labelled open issues, in the project's repositories. */
export interface GitHubSyncResult {
  created: number;
  /** Linked to a task already doing the same work (a Jira issue naming it, or vice versa) instead of becoming one of their own. */
  linked: number;
  /** Already had a task of their own from an earlier run. */
  skipped: number;
  total: number;
  /** The issue label taken (delivery.github-intake-label); null when every open issue was. */
  label: string | null;
  repos: string[];
  warnings: string[];
}

/** What Sync sources ran: Jira and GitHub intake together, one lock per project. A source the project does not use is null. */
export interface SourcesSyncResult {
  jira: SyncResult | null;
  jiraError: string | null;
  github: GitHubSyncResult | null;
  githubError: string | null;
  /** Why nothing ran at all: the project takes its tasks from no source. Null when an intake ran. */
  nothingToSync?: string | null;
}

export interface DeliveryConfig {
  approvalThreshold: number;
  /** Configured Jira project; null when the setting is empty. */
  jiraProjectKey: string | null;
  /** Whether the project's new tasks start as Jira issues (New tasks go to: JIRA_AND_CRUISE) — Add Task opens on From Jira. */
  newTasksInJira?: boolean;
  /**
   * Why you may act on nothing in this project's Delivery — no task, no chat, no list action — or null when you may: you
   * hold no role in it. What a task's phase decides is on the task (`DeliveryTask.actionRefusal`).
   */
  actionRefusal?: string | null;
  /** Why Sync sources has nothing to run in this project — it takes its tasks from no source — or null. */
  syncRefusal?: string | null;
  /** Base of an issue link, e.g. `https://your-org.atlassian.net/browse`; null when unset. */
  jiraBrowseUrl: string | null;
  /** The branch every task branch starts from and merges back into — delivery.base-branch; null while the project names none. */
  baseBranch: string | null;
  /**
   * What each phase a task can be assigned runs on when its card does not choose: phase name -> "local" | "external" |
   * "external:<agent>". The card's "Default — …".
   */
  executorDefaults: Record<string, string>;
  /** The project's Claude subscription when something is wrong with it — paused, or missing; null where sessions do not run here. */
  claudeSubscription: ClaudeSubscriptionStatus | null;
}

/** What the banner says about the open project's Claude subscription. */
export interface ClaudeSubscriptionStatus {
  /** No subscription at all: its Claude sessions cannot start. */
  missing: boolean;
  /** Its usage limit was reached: the queue is paused until the pause ends by itself, or a manager resumes it or replaces the token. */
  paused: boolean;
  pausedAt: string | null;
  /** When the pause ends by itself; null while it is not paused, or when only a manager's resume ends it. */
  resumeAt: string | null;
  /** Whose Claude plan the sessions use. */
  owner: string | null;
  /** What the CLI said when the usage limit was reached, the API key was refused or its rate limit held. */
  reason: string | null;
  /** How the project's Claude runs sign in: its subscription's token, or its Anthropic API key. */
  method?: "SUBSCRIPTION" | "API_KEY";
  /** Why it is paused: a subscription's usage limit, or an API key's credit, refusal or rate limit. */
  kind?: "USAGE_LIMIT" | "CREDIT" | "INVALID_KEY" | "RATE_LIMIT" | "INVALID_TOKEN" | null;
  /** Whose the credential in use is: the organization's, or the project's own; null when it has none. */
  source?: "ORG" | "PROJECT" | null;
  /** Missing, and the project has Codex or Gemini connected: its work has an engine to run on, so the banner says nothing. */
  anotherEngineConnected?: boolean;
}

/** One field as it exists on a real issue. */
export interface JiraIssueField {
  id: string;
  /** Jira's label for the field. */
  name: string;
  custom: boolean;
  /** An empty field still exists and still has the id you came for. */
  hasValue: boolean;
  /** Its value flattened to text and truncated; null when empty. */
  preview: string | null;
}

export interface JiraFieldRef {
  purpose: string;
  fieldId: string;
  /** The field's label on that issue; null when the issue has no such field at all. */
  nameInProject: string | null;
  /** Present but empty is a different answer from missing. */
  hasValue: boolean;
}

export interface JiraFields {
  issueKey: string;
  summary: string | null;
  fields: JiraIssueField[];
  portalFields: JiraFieldRef[];
}

// --- Sources: the source collector's snapshots of a task ---

/** QUEUED and COLLECTING are under way; READY holds all it wanted, PARTIAL not all, FAILED not even the ticket. */
export type SnapshotStatus = "QUEUED" | "COLLECTING" | "READY" | "PARTIAL" | "FAILED";
export type SnapshotTrigger = "PHASE_START" | "REFRESH" | "FULL_REWORK" | "AGENT";
export type SourceItemKind = "JIRA_ISSUE" | "JIRA_ATTACHMENT" | "JIRA_LINKED_ISSUE" | "FIGMA" | "REPOSITORY" | "CONFLUENCE_PAGE" | "DATA_API" | "LOGS";

export interface SnapshotSummary {
  number: number;
  status: SnapshotStatus;
  trigger: SnapshotTrigger;
  requestedBy: string;
  queuedAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  /** The issue's `updated` when it was read. */
  jiraUpdatedAt: string | null;
  /** When a phase start found the issue changed since; the snapshot itself stays as it was. */
  staleSince: string | null;
  error: string | null;
}

/** One thing a snapshot holds — or wanted and could not load, with what went wrong. */
export interface SourceItemView {
  sourceId: string;
  kind: SourceItemKind;
  title: string | null;
  ref: string | null;
  /** Its file, relative to the snapshot's folder; null when nothing was saved. */
  path: string | null;
  /** A repository's commit, a design's version. */
  revision: string | null;
  status: "LOADED" | "NOT_LOADED";
  reason: string;
  problem: string | null;
  loadedBy: string;
  sizeBytes: number | null;
  at: string | null;
}

export interface SnapshotDetail {
  snapshot: SnapshotSummary;
  items: SourceItemView[];
}

/** A kind of source one may ask a snapshot for, and what its `ref` is: an issue key, a link, an id. */
export interface SourceKind {
  kind: string;
  ref: string;
}

/** Where a request stands: LOADED when the snapshot already has it, QUEUED while the collector loads it. */
export interface SourceRequestAnswer {
  id: string;
  status: "LOADED" | "QUEUED";
}

/**
 * Settings → Sources → Phases as the tab shows it: whether the task's phases read its snapshot besides the Jira excerpt.
 * `chosen` is what counts in per-task; `reads` is the outcome; `waitSeconds` how long a phase start waits for a snapshot.
 */
export interface PhaseReading {
  mode: "off" | "per-task" | "all";
  chosen: boolean;
  reads: boolean;
  waitSeconds: number;
}

export interface TaskSources {
  collector: { enabled: boolean; collectOnPhaseStart: boolean; problem: string | null };
  /** Newest first. */
  snapshots: SnapshotSummary[];
  current: SnapshotDetail | null;
  /** What a person may ask the newest finished snapshot for. */
  kinds: SourceKind[];
  reading?: PhaseReading | null;
}

export interface PhaseDocument {
  phase: string;
  fileName: string;
  content: string;
  source: "s3" | "disk" | "worktree" | "github";
  repo: string;
  /** PLAN docs only: the plan carries a Decomposition section with real content — the PR-size guardrail fired. */
  decompositionFlagged: boolean;
  /** SHA-256 of `content`: an edit sends it back, so a document changed meanwhile is not overwritten. */
  contentHash: string;
}

/** What an edit answers: where the edit's text now is ("GitHub", "working copy", "store") — the tab reads the document again itself. */
export interface PhaseDocumentEdit {
  writtenTo: string[];
  /** What the person should know of a save that passed: the portal's working copy still holding the old text, which the tab may show. */
  warnings: string[];
}

/** A short summary of a phase document: markdown bullet lines, written on every ask and kept nowhere. */
export interface PhaseDocumentSummary {
  summary: string;
  /** The `contentHash` of the text it was written from — read when asked, so it may be newer than the one the tab shows. */
  contentHash: string;
}

export interface TaskBug {
  key: string;
  summary: string;
  status: string;
  issueType: string;
  assignee: string | null;
  description: string | null;
}

export interface BugFixPrInfo {
  repo: string;
  prUrl: string | null;
  merged: boolean;
  /** Closed on GitHub without being merged — it no longer holds its bug back. */
  closed: boolean;
  approvalCount: number;
  /** Of those approvals, how many are not a configured bot's — the auto-merge needs at least one. */
  humanApprovalCount: number;
}

export interface BugFixFeedbackInfo {
  source: string;
  author: string | null;
  comment: string;
  createdAt: string | null;
}

export interface BugFix {
  bugKey: string;
  status: string;
  logOutput: string | null;
  startedAt: string | null;
  mergedAt: string | null;
  /** Last time the fix row changed (any save) — liveness signal for spotting a hung fix. */
  updatedAt: string | null;
  /** How many times QA sent the bug back after a merged fix (0 = first attempt). */
  reworkCount: number;
  prs: BugFixPrInfo[];
  feedback: BugFixFeedbackInfo[];
  fixReport: string | null;
}

export interface EngineInfo {
  id: string;
  displayName: string;
  /** The model names offered for it — the platform's list; any other name may be typed. */
  models: string[];
  supportedAuth: string[];
  /** How a project that names no method for it signs it in: Claude by subscription, the others by API key. */
  defaultAuth?: string;
  /** Whether the open organization may run it by subscription: Codex and Gemini only where the platform allows it. */
  subscriptionAllowed?: boolean;
}

export interface DeleteDeliveryTaskResult {
  issueKey: string;
  cascade: boolean;
  actions: string[];
  warnings: string[];
}

export type RepoState = "PRESENT" | "MISSING" | "NOT_A_GIT_REPO";
/**
 * A repository's guide for agents — its root AGENTS.md, or the CLAUDE.md it commits instead: "committed" is the
 * repository's own, "generated" the portal's local file. `updatedAt` is a generated one's last generation or update, a
 * committed one's last commit; `engine` names who is writing it while `generating`.
 */
export interface AgentsFileInfo {
  present: boolean;
  generating: boolean;
  error?: string | null;
  source?: "committed" | "generated" | null;
  fileName?: string | null;
  updatedAt?: string | null;
  engine?: string | null;
}
export interface RepoRefreshInfo { lastFetchedAt: string | null; status: string | null; error: string | null; }
export interface RepoStatus { repo: string; state: RepoState; localPath: string; agentsFile?: AgentsFileInfo | null; refresh?: RepoRefreshInfo | null; }
export interface RepoInitStatusResponse { basePath: string; inProgress: boolean; repos: RepoStatus[]; refreshInProgress: boolean; }
export interface RepoAgentsFile { repo: string; fileName: string; source: "committed" | "generated"; content: string; }
export type RepoInitStepStatus = "QUEUED" | "CLONING" | "DONE" | "FAILED" | "SKIPPED";
export interface RepoInitSummary { total: number; cloned: number; failed: number; skipped: number; }
export interface RepoInitProgressEvent {
  type: "progress" | "finished";
  repo?: string;
  status?: RepoInitStepStatus;
  message?: string;
  summary?: RepoInitSummary;
}


export interface QaTaskCard {
  number: number;
  status: string | null;
  infraStatus: string | null;
  deployedRepos: Record<string, string>;
  failedDeployments: string[];
  prTitle: string | null;
}

export interface QaStatusResponse {
  configured: boolean;
  appUrl: string | null;
  availableNumbers: number[];
  queuedCount: number;
  activelyTestingCount: number;
  lastSyncedAt: string | null;
  taskCard: QaTaskCard | null;
}

/**
 * The QA hand-over approving REVIEW starts — the Jira fields Settings names, worked out and written before the task moves
 * to QA — while there is something to show: one under way, or one that failed while the task still waits on it. What a
 * hand-over wrote is in Jira, not here.
 */
export interface JiraHandoverInfo {
  state: "RUNNING" | "FAILED";
  /** Why it failed. */
  error: string | null;
  startedAt: string;
  finishedAt: string | null;
  /** The task closes after this hand-over with no QA phase: it hands over to the release, Migration config alone. */
  qaSkipped?: boolean;
}

/** One field of Fill in by hand, prefilled with what the last attempt made or the field's empty shape. */
export interface JiraHandoverFormField {
  field: "QA_NOTES" | "MIGRATION_CONFIG";
  /** "Notes for QA", "Migration config". */
  label: string;
  /** The Jira field it is written into, e.g. customfield_10000. */
  jiraField: string;
  text: string;
  /** Written as `text` whatever is sent: Notes for QA of a task that skips QA. */
  readOnly?: boolean;
}

export interface JiraHandoverForm {
  fields: JiraHandoverFormField[];
  /** The Jira issue the texts go to: the task's own, or the one linked to it. */
  issueKey: string;
  /** The task closes after this hand-over with no QA phase. */
  qaSkipped?: boolean;
}

/** Fill in by hand's texts; a blank one says there is nothing to add. */
export interface JiraHandoverByHand {
  qaNotes?: string;
  migrationConfig?: string;
}

/** One row of the external-agent registry (Settings → Agents). */
export interface AgentInfo {
  id: string;
  name: string;
  ownerEmail: string;
  phases: string[];
  status: "ACTIVE" | "DISABLED";
  lastSeenAt: string | null;
  createdAt: string | null;
  skills: AgentSkillsInfo;
}

/** The skills an agent reported, against the ones the project gives the phases it serves. */
export interface AgentSkillsInfo {
  /** When a claim or a heartbeat of the agent last carried its skills; null: never. */
  reportedAt: string | null;
  /** The engine it reported, by its id (one of [ENGINE]'s); null: none reported. */
  engine: string | null;
  /** How many usable skills the project gives the agent's phases, each counted once. */
  used: number;
  /** Per phase of the agent, the skills the phase uses that the agent did not report; empty when it lacks none. */
  missing: { phase: DeliveryPhase; skills: string[] }[];
}

/**
 * What the signed-in person may do on the Agents tab. Comes from the server so the role-to-phase rules
 * live in one place: a second copy here would quietly drift from the one that actually decides.
 */
export interface AgentPermissions {
  isAdmin: boolean;
  myEmail: string | null;
  allowedPhases: string[];
}

/** The plaintext token appears here exactly once — on create and on regenerate. */
export interface AgentCreatedResponse {
  agent: AgentInfo;
  token: string;
}

export const deliveryApi = {
  /** Paged + filtered list. Everything the filter bar holds is applied server-side. */
  listPage: (params: URLSearchParams) =>
    apiClient.get<DeliveryTaskPage>(`/api/delivery/page?${params}`).then((r) => r.data),

  filterOptions: () =>
    apiClient.get<DeliveryFilterOptions>("/api/delivery/filter-options").then((r) => r.data),

  /** The pipeline's stages. Static on the server, so it is fetched once and kept. */
  phaseGroups: () =>
    apiClient.get<PhaseGroupInfo[]>("/api/delivery/phase-groups").then((r) => r.data),

  getByIssueKey: (issueKey: string) =>
    apiClient.get<DeliveryTask>(`/api/delivery/by-key/${encodeURIComponent(issueKey)}`).then((r) => r.data),

  getById: (id: string) =>
    apiClient.get<DeliveryTask>(`/api/delivery/${id}`).then((r) => r.data),

  /**
   * The session log past the `length` characters of epoch `epoch` a previous read gave — what came since — or the whole
   * log, from 0, with no previous read or when the log was replaced meanwhile.
   */
  getLog: (id: string, since?: { length: number; epoch: number }) =>
    apiClient
      .get<TaskLogRead>(`/api/delivery/${id}/log`, { params: since && since.length > 0 ? { after: since.length, epoch: since.epoch } : undefined })
      .then((r) => r.data),

  getArchivedLogs: (id: string) =>
    apiClient.get<ArchivedLogSummary[]>(`/api/delivery/${id}/logs`).then((r) => r.data),

  getArchivedLog: (id: string, logId: string) =>
    apiClient.get<ArchivedLog>(`/api/delivery/${id}/logs/${logId}`).then((r) => r.data),

  getDocs: (id: string) =>
    apiClient.get<PhaseDocument[]>(`/api/delivery/${id}/docs`).then((r) => r.data),

  /** The task's snapshots — what the source collector took for it — and the newest one in full. */
  getSources: (id: string) =>
    apiClient.get<TaskSources>(`/api/delivery/${id}/sources`).then((r) => r.data),

  getSnapshot: (id: string, number: number) =>
    apiClient.get<SnapshotDetail>(`/api/delivery/${id}/sources/${number}`).then((r) => r.data),

  /** A new snapshot of the task; the one before it stays as it is. */
  refreshSources: (id: string) =>
    apiClient.post<SnapshotSummary>(`/api/delivery/${id}/sources/refresh`).then((r) => r.data),

  /** Deletes snapshot [number] of the task — its items and its files. */
  deleteSnapshot: (id: string, number: number) => apiClient.delete(`/api/delivery/${id}/sources/${number}`).then(() => undefined),

  /** Switches the task on or off for Settings → Sources → Phases per-task. */
  chooseSnapshotReading: (id: string, on: boolean) =>
    apiClient.put<PhaseReading>(`/api/delivery/${id}/sources/reading`, { on }).then((r) => r.data),

  /** One more source for the task's newest finished snapshot, under the caller's name. */
  requestSource: (id: string, body: { kind: string; ref: string; reason: string }) =>
    apiClient.post<SourceRequestAnswer>(`/api/delivery/${id}/sources/requests`, body).then((r) => r.data),

  /** An API path to a file of a snapshot — fetched through the client, never a plain link: it needs the token. */
  sourceFileUrl: (id: string, number: number, path: string) =>
    `/api/delivery/${id}/sources/${number}/file?path=${encodeURIComponent(path)}`,

  getSourceText: (id: string, number: number, path: string) =>
    apiClient
      .get<string>(`/api/delivery/${id}/sources/${number}/file?path=${encodeURIComponent(path)}`, { responseType: "text" })
      .then((r) => r.data),

  getSourceBlob: (id: string, number: number, path: string) =>
    apiClient
      .get<Blob>(`/api/delivery/${id}/sources/${number}/file?path=${encodeURIComponent(path)}`, { responseType: "blob" })
      .then((r) => r.data),

  sendDocToJira: (id: string, phase: string, repo?: string) => {
    const qs = repo ? `?repo=${encodeURIComponent(repo)}` : "";
    return apiClient.post<{ message: string }>(`/api/delivery/${id}/docs/${phase}/send-to-jira${qs}`).then((r) => r.data);
  },

  /** A person's edit of the document of the phase waiting for approval; `base` is the hash of the text they opened. */
  editDoc: (id: string, phase: string, repo: string, content: string, base: string) =>
    apiClient
      .put<PhaseDocumentEdit>(`/api/delivery/${id}/docs/${phase}?repo=${encodeURIComponent(repo)}`, { content, base })
      .then((r) => r.data),

  /** A short summary of a phase document, written by Claude on every ask — the call waits for it, up to a minute. */
  summarizeDoc: (id: string, phase: string, repo: string) =>
    apiClient
      .post<PhaseDocumentSummary>(`/api/delivery/${id}/docs/${phase}/summary?repo=${encodeURIComponent(repo)}`)
      .then((r) => r.data),

  create: (issueKey: string) =>
    apiClient.post<DeliveryTask>("/api/delivery/create", { issueKey }).then((r) => r.data),

  /** A task made in Cruise, with no Jira issue behind it. */
  createInCruise: (request: CreateCruiseTaskRequest) =>
    apiClient.post<DeliveryTask>("/api/delivery/tasks", request).then((r) => r.data),

  /** The text of a task made in Cruise, edited by hand. */
  updateDescription: (id: string, description: string | null) =>
    apiClient.put<DeliveryTask>(`/api/delivery/${id}/description`, { description }).then((r) => r.data),

  startPhase: (id: string) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/start-phase`).then((r) => r.data),

  continuePhase: (id: string) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/continue`).then((r) => r.data),

  stopPhase: (id: string) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/stop-phase`).then((r) => r.data),

  requestChanges: (id: string, comment: string, repos?: string[]) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/request-changes`, { comment, repos }).then((r) => r.data),

  /** Re-read the task's PRs now — approvals and PR Info — instead of waiting for the review monitor's next pass. */
  refreshPrStatus: (id: string) =>
    apiClient
      .post<RefreshPrStatusResult>(`/api/delivery/${id}/refresh-pr-status`)
      .then((r) => r.data),

  /** Merge the base branch into one repository's conflicting pull request — the base wins every conflict. */
  mergeConflicts: (id: string, repo: string) =>
    apiClient.post<MergeConflictsResult>(`/api/delivery/${id}/merge-conflicts`, { repo }).then((r) => r.data),

  /** Merge one repository's pull request from Cruise — the project's Lead, under their own GitHub token. */
  mergePullRequest: (id: string, repo: string) =>
    apiClient.post<PullRequestMergeResponse>(`/api/delivery/${id}/repos/${encodeURIComponent(repo)}/merge`).then((r) => r.data),

  /** Merge every ready pull request of the task; the answer says per repository what became of it. */
  mergeAllPullRequests: (id: string) =>
    apiClient.post<PullRequestMergeResponse>(`/api/delivery/${id}/merge`).then((r) => r.data),

  /** Close as done: whatever runs is stopped and the task goes to Done from its phase. */
  closeTask: (id: string, body: CloseTaskRequest) =>
    apiClient.post<CloseTaskResponse>(`/api/delivery/${id}/close`, body).then((r) => r.data),

  qaRework: (id: string, comment?: string, repos?: string[]) =>
    apiClient
      .post<{ started: boolean }>(`/api/delivery/${id}/qa-rework`, { comment: comment || undefined, repos })
      .then((r) => r.data),

  /**
   * Changes a phase's skills for this task, until the phase starts: `enabled` turns them on or off (its `skillPhases`),
   * `skipped` replaces the offered skills it turns off (its `skippedSkills`; `[]` is the project's choice again).
   */
  setPhaseSkills: (id: string, phase: DeliveryPhase, change: PhaseSkillsChange) =>
    apiClient.put<DeliveryTask>(`/api/delivery/${id}/phases/${phase}/skills`, change).then((r) => r.data),

  setAutopilot: (id: string, enabled: boolean) =>
    apiClient.put<DeliveryTask>(`/api/delivery/${id}/autopilot`, { enabled }).then((r) => r.data),

  /** Hand the task's GitHub identity to someone, or pass null to fall back to Jira's assignee. */
  setOwner: (id: string, email: string | null) =>
    apiClient.put<DeliveryTask>(`/api/delivery/${id}/owner`, { email }).then((r) => r.data),

  advancePhase: (id: string, autoStart: boolean = false) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/advance?autoStart=${autoStart}`).then((r) => r.data),

  /** What Fill in by hand opens with: each QA hand-over field, prefilled. */
  handoverForm: (id: string) =>
    apiClient.get<JiraHandoverForm>(`/api/delivery/${id}/handover/form`).then((r) => r.data),

  /** Fill in by hand: the texts go to Jira as the QA hand-over, and the task moves on as an approval would move it. */
  handoverByHand: (id: string, body: JiraHandoverByHand) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/handover/by-hand`, body).then((r) => r.data),
  /** Replace in Jira (true) or Keep as it is (false), for a hand-over field left as a person wrote it. */
  decideKeptHandoverField: (id: string, field: HandoverKeptView["field"], replace: boolean) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/handover/kept/${field}`, { replace }).then((r) => r.data),

  /** Let Cruise go on past every flag that stopped the task, with a note for the agent or none. */
  continueWithCruise: (id: string, comment: string) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/needs-human/continue`, { comment }).then((r) => r.data),

  /** Take over a task Cruise stopped: it is closed in Cruise, its pull requests and issues stay as they are. */
  takeOverFromCruise: (id: string, comment: string) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/needs-human/take-over`, { comment }).then((r) => r.data),

  delete: (id: string, cascade: boolean = false) =>
    apiClient.delete<DeleteDeliveryTaskResult>(`/api/delivery/${id}?cascade=${cascade}`).then((r) => r.data),


  /** Jira and GitHub intake together, under the project's one intake lock. */
  syncSources: () =>
    apiClient.post<SourcesSyncResult>("/api/delivery/sync-sources").then((r) => r.data),

  /** Links a GitHub issue ("org/repo#123" or its URL) or a Jira key ("ACME-1502") to the task by hand. */
  linkItem: (id: string, item: string) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/links`, { item }).then((r) => r.data),

  /** Drops a non-primary link — the task and that item are different work for good. The server refuses a primary one. */
  unlinkItem: (id: string, linkId: string) =>
    apiClient.delete<DeliveryTask>(`/api/delivery/${id}/links/${linkId}`).then((r) => r.data),

  /** Folds this untouched task into another by its key; this task is deleted and the other is returned. */
  duplicateOf: (id: string, key: string) =>
    apiClient.post<DeliveryTask>(`/api/delivery/${id}/duplicate-of`, { key }).then((r) => r.data),

  getConfig: () =>
    apiClient.get<DeliveryConfig>("/api/delivery/config").then((r) => r.data),

  getEngines: () =>
    apiClient.get<EngineInfo[]>("/api/delivery/engines").then((r) => r.data),

  jiraStatuses: (project?: string) =>
    apiClient
      .get<string[]>(`/api/delivery/jira/statuses${project ? `?project=${encodeURIComponent(project)}` : ""}`)
      .then((r) => r.data),

  jiraLabels: (query: string, page: number, size = 25) =>
    apiClient
      .get<JiraLabelPage>(
        `/api/delivery/jira/labels?page=${page}&size=${size}${query ? `&query=${encodeURIComponent(query)}` : ""}`,
      )
      .then((r) => r.data),

  jiraProjects: () =>
    apiClient.get<JiraProjectInfo[]>("/api/delivery/jira/projects").then((r) => r.data),

  /** The GitHub organization's members, for the reviewer pickers. */
  githubMembers: () =>
    apiClient.get<GitHubMemberList>("/api/delivery/github/members").then((r) => r.data),

  /** Every field on ONE issue, with ids and current values — how you find a custom-field id. */
  jiraFields: (issueKey: string) =>
    apiClient
      .get<JiraFields>(`/api/delivery/jira/fields?issue=${encodeURIComponent(issueKey)}`)
      .then((r) => r.data),

  updatePhases: (id: string, phases: string[]) =>
    apiClient.put<DeliveryTask>(`/api/delivery/${id}/phases`, { phases }).then((r) => r.data),

  availableRepos: () =>
    apiClient.get<string[]>("/api/delivery/repos/available").then((r) => r.data),

  setRepoTargets: (id: string, repos: string[]) =>
    apiClient.put<DeliveryTask>(`/api/delivery/${id}/repos`, { repos }).then((r) => r.data),

  jiraIssueTypes: () =>
    apiClient.get<string[]>("/api/delivery/jira/issue-types").then((r) => r.data),

  /** Report bug on a task made in Cruise, in a QA phase: the bug-fix flow then fixes it. */
  reportBug: (id: string, bug: { title: string; description?: string }) =>
    apiClient.post<TaskBug>(`/api/delivery/${id}/bugs`, bug).then((r) => r.data),

  bugs: (id: string) =>
    apiClient.get<TaskBug[]>(`/api/delivery/${id}/bugs`).then((r) => r.data),

  bugFixes: (id: string) =>
    apiClient.get<BugFix[]>(`/api/delivery/${id}/bugfixes`).then((r) => r.data),

  /** Re-read every open fix pull request of the task from GitHub now — merged, closed, approvals. */
  refreshBugFixes: (id: string) =>
    apiClient.post<RefreshBugFixesResult>(`/api/delivery/${id}/bugfixes/refresh`).then((r) => r.data),

  retryBugFix: (taskId: string, bugKey: string) =>
    apiClient.post(`/api/delivery/${taskId}/bugs/${encodeURIComponent(bugKey)}/retry`).then((r) => r.data),

  reworkBugFix: (taskId: string, bugKey: string) =>
    apiClient.post<{ started: boolean }>(`/api/delivery/${taskId}/bugs/${encodeURIComponent(bugKey)}/rework`, {}).then((r) => r.data),

  fullRework: (id: string, fromPhase: DeliveryPhase, comment?: string, repos?: string[]) =>
    apiClient
      .post<{ warnings: string[] }>(`/api/delivery/${id}/full-rework`, { fromPhase, comment: comment || undefined, repos })
      .then((r) => r.data),

  fullReworkBugFix: (taskId: string, bugKey: string, comment?: string) =>
    apiClient
      .post<{ warnings: string[] }>(
        `/api/delivery/${taskId}/bugs/${encodeURIComponent(bugKey)}/full-rework`,
        comment ? { comment } : {},
      )
      .then((r) => r.data),

  requestBugFixChanges: (taskId: string, bugKey: string, comment: string) =>
    apiClient
      .post<{ started: boolean }>(`/api/delivery/${taskId}/bugs/${encodeURIComponent(bugKey)}/request-changes`, { comment })
      .then((r) => r.data),

  reposStatus: () =>
    apiClient.get<RepoInitStatusResponse>("/api/delivery/repos/status").then((r) => r.data),

  initRepos: () =>
    apiClient.post<{ message: string }>("/api/delivery/repos/init").then((r) => r.data),

  refreshRepos: () =>
    apiClient.post<{ message: string }>("/api/delivery/repos/refresh").then((r) => r.data),

  repoAgentsFile: (repo: string) =>
    apiClient
      .get<RepoAgentsFile>(`/api/delivery/repos/${encodeURIComponent(repo)}/agents-file`)
      .then((r) => r.data),

  /** Generates the repository's AGENTS.md, or updates the generated one; `engine` is the engine that writes it. */
  generateAgentsFile: (repo: string) =>
    apiClient
      .post<{ message: string; engine: string }>(`/api/delivery/repos/${encodeURIComponent(repo)}/agents-file`)
      .then((r) => r.data),

  qaStatus: (id: string) =>
    apiClient.get<QaStatusResponse>(`/api/delivery/${id}/qa/status`).then((r) => r.data),

  startQa: (id: string, mode: "MANUAL" | "AUTO", testServerNumber?: number) =>
    apiClient
      .post<{ message: string; warnings: string[] }>(`/api/delivery/${id}/qa/start`, { mode, testServerNumber })
      .then((r) => r.data),

  /** Phases a manager may hand to an agent right now (manager only). Empty = the registry serves none. */
  assignablePhases: () =>
    apiClient.get<string[]>("/api/delivery/phase-executors/assignable").then((r) => r.data),

  /** Assign who runs which phase of ONE task (manager only). Omit a phase to keep it local. */
  updatePhaseExecutors: (id: string, executors: Record<string, string>) =>
    apiClient.put<DeliveryTask>(`/api/delivery/${id}/phase-executors`, { executors }).then((r) => r.data),

  listAgents: () =>
    apiClient.get<AgentInfo[]>("/api/delivery/agents").then((r) => r.data),

  agentPermissions: () =>
    apiClient.get<AgentPermissions>("/api/delivery/agents/permissions").then((r) => r.data),

  /** An agent brief by its key — analyst, implement, qa — as markdown with this portal's address in it. */
  agentBrief: (key: string) =>
    apiClient
      .get<string>(`/api/delivery/agents/briefs/${encodeURIComponent(key)}`, { responseType: "text" })
      .then((r) => r.data),

  createAgent: (body: { name: string; ownerEmail: string; phases: string[] }) =>
    apiClient.post<AgentCreatedResponse>("/api/delivery/agents", body).then((r) => r.data),

  updateAgent: (id: string, body: { ownerEmail?: string; phases?: string[]; status?: string }) =>
    apiClient.put<AgentInfo>(`/api/delivery/agents/${id}`, body).then((r) => r.data),

  regenerateAgentToken: (id: string) =>
    apiClient.post<AgentCreatedResponse>(`/api/delivery/agents/${id}/regenerate`).then((r) => r.data),
};
