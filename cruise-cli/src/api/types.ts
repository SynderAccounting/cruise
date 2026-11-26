/** Shapes of the portal's JSON, copied by hand like cruise-ui does; only the fields the CLI reads. */

export interface AuthResponse {
  accessToken: string;
  refreshToken: string;
  tokenType: string;
}

/** A project the person can open, with the roles they hold in it. */
export interface ProjectSummary {
  id: string;
  key: string;
  name: string;
  roles: string[];
}

/** An organization the person belongs to, with the projects they can open in it; sent by portals with several organizations per person. */
export interface OrganizationSummary {
  id: string;
  slug: string;
  name: string;
  status: string;
  manager: boolean;
  projects: ProjectSummary[];
}

export interface UserResponse {
  id: string;
  email: string;
  firstName: string | null;
  lastName: string | null;
  roles: string[];
  authProvider: string;
  /** The projects they can open (all organizations); absent from a portal older than organizations. */
  projects?: ProjectSummary[];
  /** The organization the request ran in; `slug` is absent from a portal before organizations had addresses. */
  organization?: { id?: string; name?: string; slug?: string } | null;
  /** Every organization they belong to; absent from a portal older than several organizations per person. */
  organizations?: OrganizationSummary[];
  /** The project the request ran in: the one named (`--project`), else the one they opened last, else the oldest they reach. */
  currentProjectId?: string | null;
  /**
   * The project they opened last, as the portal remembers it; null when none is remembered.
   */
  lastProjectId?: string | null;
}

export interface SystemInfoResponse {
  startedAt: string | null;
  version: string | null;
  builtAt: string | null;
}

export interface PhaseTimingInfo {
  phase: string;
  startedAt: string | null;
  completedAt: string | null;
}

export interface ExternalRunInfo {
  kind: string;
  state: string;
  agent: string | null;
  requiredAgent: string | null;
  attempt: number;
  mode: string;
  source: string | null;
}

export interface RepoTargetInfo {
  repo: string;
  branch: string;
  branchCreated: boolean;
  prUrl: string | null;
  approvalCount: number;
  humanApprovalCount: number;
  prState: string | null;
  prConflicts: boolean | null;
  prUnresolvedThreads: number | null;
  prCiState: string | null;
}

/** One change request on a task: Request Changes, or a QA rework with a comment. */
export interface FeedbackInfo {
  phase: string;
  author: string | null;
  comment: string;
  createdAt: string | null;
  /** Repositories the request applied to; null when it applied to all of them. */
  repos: string[] | null;
}

export interface JiraHandoverInfo {
  /** RUNNING while the fields are worked out; FAILED while the task waits after one that could not finish. */
  state: "RUNNING" | "FAILED";
  error: string | null;
  startedAt: string;
  finishedAt: string | null;
}

export interface DeliveryTaskResponse {
  id: string;
  issueKey: string;
  summary: string | null;
  issueType: string | null;
  phase: string;
  phaseStatus: string;
  phases: string[];
  startedBy: string | null;
  assignee: string | null;
  assigneeEmail: string | null;
  operatorEmail: string | null;
  lastActivityAt: string | null;
  updatedAt: string | null;
  /**
   * When the portal accepted the start it is still preparing (Jira, the workspaces, the documents) on a worker: the task
   * is RUNNING, but its session has not started. Null otherwise. Test it with `preparing` in delivery/rules.
   */
  preparingSince: string | null;
  jiraStatus: string | null;
  jiraLabels: string[];
  jiraTransitionError: string | null;
  githubTokenError: string | null;
  reworkWarning: string | null;
  /**
   * The QA hand-over approving REVIEW starts — the Jira fields Settings names, worked out and written before the task moves
   * to QA — while one runs, or failed and the task waits on it. Null otherwise.
   */
  jiraHandover?: JiraHandoverInfo | null;
  queued: boolean;
  autopilot: boolean;
  /** IMPLEMENT failed, yet every repository has a PR or its implement.md: the card offers "Approve anyway". */
  approvableDespiteFailure: boolean;
  /** Whether the caller may start and approve the QA phases: the QA role, an admin, or the dev-testing label. */
  canActOnQa: boolean;
  /** REVIEW is run by the external agent that implemented the task, so there is nothing to start. */
  reviewByAgent: boolean;
  /** The repository whose session runs now, counted within the rework scope when there is one. */
  currentRepoIndex: number;
  /** Repositories the rework in flight applies to; null when the run covers all of them. */
  reworkRepos: string[] | null;
  externalRun: ExternalRunInfo | null;
  repoTargets: RepoTargetInfo[];
  phaseTimings: PhaseTimingInfo[];
  /** The change requests people made on the task, as the card's Feedback tab lists them. */
  feedbackHistory: FeedbackInfo[];
}

export interface DeliveryTaskPageResponse {
  items: DeliveryTaskResponse[];
  totalElements: number;
  totalPages: number;
  page: number;
}

/** What Start QA answered: the portal's own line, and what went wrong around it (a Jira move it could not make). */
export interface StartQaResponse {
  message: string;
  warnings: string[];
}

/** The test server a task is deployed on, as the QA app reports it. */
export interface QaTaskCard {
  number: number;
  status: string | null;
  infraStatus: string | null;
  /** Repository → the branch deployed from it. */
  deployedRepos: Record<string, string>;
  failedDeployments: string[];
  prTitle: string | null;
}

/** A stage of the pipeline and its phases, as the project has them: one without QA has no QA stage. */
export interface PhaseGroupInfo {
  group: string;
  label: string;
  phases: string[];
}

/** The QA app's state for one task, the card's QA environment panel. Only `configured` is certain to be there. */
export interface QaStatusResponse {
  configured: boolean;
  appUrl?: string | null;
  /** Test servers free to deploy on, by number. */
  availableNumbers?: number[];
  queuedCount?: number;
  activelyTestingCount?: number;
  lastSyncedAt?: string | null;
  taskCard?: QaTaskCard | null;
}

/** The portal's delivery settings the CLI reads; only what it uses. */
export interface DeliveryConfig {
  /** The branch every task branch starts from and merges back into. */
  baseBranch: string;
}

/** What Merge conflicts did: `started` is false when GitHub, asked again, reports no conflicts any more. */
export interface MergeConflictsResponse {
  started: boolean;
  message: string;
  task: DeliveryTaskResponse;
}

/** An acceptance bug: a Jira child of the task whose type is a bug. */
export interface TaskBug {
  key: string;
  summary: string;
  /** Its Jira status. */
  status: string;
  issueType: string;
  assignee: string | null;
  description: string | null;
}

export interface BugFixPr {
  repo: string;
  prUrl: string | null;
  merged: boolean;
  /** Closed on GitHub without being merged; absent from a portal older than this field. */
  closed?: boolean;
  approvalCount: number;
  humanApprovalCount: number;
}

/** A change request on a fix: a person's (HUMAN) or a review comment's on its pull request (GITHUB). */
export interface BugFixFeedback {
  source: string;
  author: string | null;
  comment: string;
  createdAt: string | null;
}

/** The portal's automated fix of an acceptance bug. */
export interface BugFix {
  bugKey: string;
  /** PENDING, RUNNING, PR_OPEN, MONITORING, MERGED or FAILED. */
  status: string;
  /** The fix's session log: its last 20,000 characters. */
  logOutput: string | null;
  startedAt: string | null;
  mergedAt: string | null;
  updatedAt: string | null;
  /** How many times the fix was started over after a merge (a fresh `-rN` branch each time); 0 for the first attempt. */
  reworkCount: number;
  prs: BugFixPr[];
  feedback: BugFixFeedback[];
  fixReport: string | null;
}

/**
 * A log the task's log replaced: `phase`'s, which the task had as its `epoch`-th, set aside for
 * `reason` (PHASE_MOVED_ON, PHASE_STARTED, PHASES_CHANGED or FULL_REWORK) at `archivedAt`, `length` characters long.
 */
export interface ArchivedLogSummary {
  id: string;
  phase: string;
  epoch: number;
  reason: string;
  length: number;
  archivedAt: string;
}

export interface ArchivedLog extends ArchivedLogSummary {
  log: string;
}

/** One setting's value as a task sees it, and the level it comes from (TASK: set for this task only). */
export interface TaskSettingValue {
  value: string | null;
  from: "PROJECT" | "ORG" | "PLATFORM" | "DEFAULT" | "TASK";
  fallback?: string | null;
}

/** One task-scoped setting: what the next session uses, what the snapshot recorded, and what the project holds now. */
export interface TaskSettingEntry {
  key: string;
  group: string;
  next: TaskSettingValue;
  snapshot: TaskSettingValue | null;
  backend: TaskSettingValue;
  /** The task keeps this setting at its version: `next` is the kept value, `backend` the project's now. */
  kept: boolean;
  /** The kept value was set for this task: a change made here, not a difference from the project. */
  setForTask: boolean;
}

/** A prompt template as recorded: its level and version, or the hash of the built-in text; TASK is the task's own text. */
export interface TaskPromptUse {
  source: "BUILTIN" | "ORG" | "PROJECT" | "TASK";
  version?: number | null;
  hash?: string | null;
}

export interface TaskPromptEntry {
  key: string;
  next: TaskPromptUse;
  snapshot: TaskPromptUse | null;
  /** The template a task starting now would get. */
  backend: TaskPromptUse;
  kept: boolean;
  setForTask: boolean;
}

/** RAN: the latest run of the phase; NEXT: what its next session would use. */
export interface TaskPhaseEngine {
  phase: string;
  state: "RAN" | "NEXT";
  engine?: string | null;
  model?: string | null;
  reportedModel?: string | null;
  runner?: "LOCAL" | "EXTERNAL" | null;
  agent?: string | null;
}

export interface TaskSnapshotVersion {
  version: number;
  reason: "START" | "MID_TASK" | "USE_PROJECT" | "EDIT" | "PROJECT_APPLIED";
  createdAt: string;
  createdBy: string | null;
  /** The keys whose value or template differs from the version before (a setting key or a prompt key). */
  changedKeys: string[];
  /** Runs of the task started on this version. */
  sessions: number;
}

/** `GET /api/delivery/{taskId}/settings`. */
export interface TaskSettings {
  snapshot: TaskSnapshotVersion | null;
  entries: TaskSettingEntry[];
  prompts: TaskPromptEntry[];
  phases: TaskPhaseEngine[];
  versions: TaskSnapshotVersion[];
  canUseProject: boolean;
  canEdit: boolean;
  /** Present from the release that lets a task keep its own prompt text. */
  canEditPrompts?: boolean;
  projectDiffers: boolean;
}
