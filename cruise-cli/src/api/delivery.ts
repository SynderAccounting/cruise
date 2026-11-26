import { CliError } from "../errors.js";
import type { ApiClient } from "./http.js";
import type {
  ArchivedLog,
  ArchivedLogSummary,
  BugFix,
  DeliveryConfig,
  DeliveryTaskResponse,
  MergeConflictsResponse,
  PhaseGroupInfo,
  QaStatusResponse,
  StartQaResponse,
  TaskBug,
  TaskSettings,
} from "./types.js";

const BASE = "/api/delivery";

/**
 * How long the calls that may do slow work before answering may take. `create` reads Jira and scans pull requests;
 * `full-rework` closes pull requests and deletes branches, and `qa-rework` prepares and launches its session, before they
 * answer. A start, a continue and `advance?autoStart=true` answer once the start is accepted and prepare it on a worker;
 * they keep this timeout all the same. Well past nginx's 60 s, so its 504 arrives first in production.
 */
export const SLOW_REQUEST_MS = 150_000;

/** The portal matches keys exactly and its keys are upper case, so every command normalises what was typed. */
export function normalizeKey(raw: string): string {
  return raw.trim().toUpperCase();
}

/** The portal's task for a Jira key, or null when it has none. */
export async function findTask(client: ApiClient, key: string): Promise<DeliveryTaskResponse | null> {
  try {
    return await client.request<DeliveryTaskResponse>("GET", `${BASE}/by-key/${encodeURIComponent(key)}`);
  } catch (error) {
    if (error instanceof CliError && error.status === 404) return null;
    throw error;
  }
}

export async function requireTask(client: ApiClient, key: string): Promise<DeliveryTaskResponse> {
  const task = await findTask(client, key);
  if (!task) throw new CliError(`No task for ${key} on ${client.server}.`);
  return task;
}

export function getTask(client: ApiClient, id: string): Promise<DeliveryTaskResponse> {
  return client.request<DeliveryTaskResponse>("GET", `${BASE}/${id}`);
}

/** Imports a Jira issue; nothing starts. Repositories come from Jira's Affected Projects or an open PR. */
export function createTask(client: ApiClient, key: string): Promise<DeliveryTaskResponse> {
  return client.request<DeliveryTaskResponse>("POST", `${BASE}/create`, { body: { issueKey: key }, timeoutMs: SLOW_REQUEST_MS });
}

/** A task made in Cruise: no Jira issue behind it. */
export interface CruiseTaskInput {
  title: string;
  description?: string;
  issueType?: string;
  repos: string[];
  devTested?: boolean;
  start?: boolean;
}

/** Makes a task in Cruise: its own key, its text, its repositories; with `start`, its first phase starts at once. */
export function createCruiseTask(client: ApiClient, input: CruiseTaskInput): Promise<DeliveryTaskResponse> {
  return client.request<DeliveryTaskResponse>("POST", `${BASE}/tasks`, {
    body: { devTested: false, start: false, ...input },
    timeoutMs: SLOW_REQUEST_MS,
  });
}

/** For a task without repositories only: replacing repositories closes the pull requests of the removed ones. */
export async function setRepos(client: ApiClient, id: string, repos: string[]): Promise<void> {
  await client.request<unknown>("PUT", `${BASE}/${id}/repos`, { body: { repos } });
}

export function availableRepos(client: ApiClient): Promise<string[]> {
  return client.request<string[]>("GET", `${BASE}/repos/available`);
}

/**
 * Starts the current phase as a fresh run. Callers re-read the task: the start is accepted, RUNNING with
 * `preparingSince`, and prepared after the answer.
 */
export async function startPhase(client: ApiClient, id: string): Promise<void> {
  await client.request<unknown>("POST", `${BASE}/${id}/start-phase`, { timeoutMs: SLOW_REQUEST_MS });
}

/** "Retry & continue": resumes a failed or hung run, keeping its work and its log. Answered like `startPhase`. */
export async function continuePhase(client: ApiClient, id: string): Promise<void> {
  await client.request<unknown>("POST", `${BASE}/${id}/continue`, { timeoutMs: SLOW_REQUEST_MS });
}

/**
 * Approves the current phase; with autoStart it also starts the next one. The request only accepts that start, RUNNING
 * with `preparingSince`, and a worker prepares it after the answer.
 */
export function advance(client: ApiClient, id: string, autoStart: boolean): Promise<DeliveryTaskResponse> {
  return client.request<DeliveryTaskResponse>("POST", `${BASE}/${id}/advance`, { query: { autoStart }, timeoutMs: SLOW_REQUEST_MS });
}

/** The whole session log, for a check of how it begins. */
export async function getLog(client: ApiClient, id: string): Promise<string> {
  return (await getLogSince(client, id, 0, undefined)).log;
}

/**
 * A read of the session log: `log` starts at character `from` of a log `length` characters long, replaced whole `epoch`
 * times.
 */
export interface LogRead {
  log: string;
  from: number;
  length?: number;
  epoch?: number;
}

/**
 * The session log past `after` characters of epoch `epoch` — what a follower has not read yet — or the whole of it,
 * from 0, when the portal replaced it meanwhile. `after` is the `length` the previous read answered, the portal's own
 * count of characters: never a length counted here, where an emoji is two.
 */
export async function getLogSince(client: ApiClient, id: string, after: number, epoch: number | undefined): Promise<LogRead> {
  const query = after > 0 && epoch !== undefined ? { after: String(after), epoch: String(epoch) } : undefined;
  const body = await client.request<{ log?: string | null; from?: number; length?: number; epoch?: number } | undefined>(
    "GET",
    `${BASE}/${id}/log`,
    { query },
  );
  return { log: body?.log ?? "", from: body?.from ?? 0, length: body?.length, epoch: body?.epoch };
}

/** The card's Stop: the portal stops the run, and any start it is preparing, and answers the task, FAILED. */
export function stopPhase(client: ApiClient, id: string): Promise<DeliveryTaskResponse> {
  return client.request<DeliveryTaskResponse>("POST", `${BASE}/${id}/stop-phase`);
}

/**
 * Request Changes off the QA phases: runs the current phase again with `comment` as guidance, in `repos` when given.
 * Answered once the run is accepted (a local one is then prepared on a worker) or handed to its agent.
 */
export async function requestChanges(client: ApiClient, id: string, comment: string, repos?: string[]): Promise<void> {
  await client.request<unknown>("POST", `${BASE}/${id}/request-changes`, { body: { comment, repos }, timeoutMs: SLOW_REQUEST_MS });
}

/**
 * "Apply to PR" on the QA phases: a rework session on the open pull requests, guided by `comment` or, without one, by the
 * latest Jira comments. The portal prepares and launches it within the request. True when a session started.
 */
export async function qaRework(client: ApiClient, id: string, comment?: string, repos?: string[]): Promise<boolean> {
  const body = await client.request<{ started?: boolean } | undefined>("POST", `${BASE}/${id}/qa-rework`, {
    body: { comment, repos },
    timeoutMs: SLOW_REQUEST_MS,
  });
  return Boolean(body?.started);
}

/**
 * Full rework: closes the scope's pull requests, deletes their branches, resets the task to `fromPhase` and starts it
 * again, all within the request. Answers what was left behind on GitHub, and a relaunch that failed.
 */
export async function fullRework(
  client: ApiClient,
  id: string,
  request: { fromPhase: string; comment?: string; repos?: string[] },
): Promise<string[]> {
  const body = await client.request<{ warnings?: string[] } | undefined>("POST", `${BASE}/${id}/full-rework`, {
    body: request,
    timeoutMs: SLOW_REQUEST_MS,
  });
  return body?.warnings ?? [];
}

/** The portal's delivery settings: the base branch, for what Merge conflicts merges. */
export function deliveryConfig(client: ApiClient): Promise<DeliveryConfig> {
  return client.request<DeliveryConfig>("GET", `${BASE}/config`);
}

/**
 * Start QA. MANUAL records the start and moves the Jira issue; AUTO asks the QA app to deploy the task on test server
 * `testServerNumber`, or on one it picks. The QA app and Jira answer within the request.
 */
export function startQa(client: ApiClient, id: string, mode: "MANUAL" | "AUTO", testServerNumber?: number): Promise<StartQaResponse> {
  return client.request<StartQaResponse>("POST", `${BASE}/${id}/qa/start`, { body: { mode, testServerNumber }, timeoutMs: SLOW_REQUEST_MS });
}

/** The pipeline's stages in the project the request runs in: every phase it has, in order — no QA phase where QA is off. */
export function phaseGroups(client: ApiClient): Promise<PhaseGroupInfo[]> {
  return client.request<PhaseGroupInfo[]>("GET", `${BASE}/phase-groups`);
}

/** The QA app's state for the task: where it is deployed, the free servers, the queue. */
export function qaStatus(client: ApiClient, id: string): Promise<QaStatusResponse> {
  return client.request<QaStatusResponse>("GET", `${BASE}/${id}/qa/status`);
}

/**
 * Merge conflicts on `repo`: the portal asks GitHub again, then starts a session (or an external agent's round) that
 * merges the base branch into the task branch, the base winning every conflict.
 */
export function mergeConflicts(client: ApiClient, id: string, repo: string): Promise<MergeConflictsResponse> {
  return client.request<MergeConflictsResponse>("POST", `${BASE}/${id}/merge-conflicts`, { body: { repo }, timeoutMs: SLOW_REQUEST_MS });
}

/** Puts the task in the portal's queue, at its end: a worker starts its phase when a session slot is free. */
export async function enqueue(client: ApiClient, id: string): Promise<void> {
  await client.request<unknown>("POST", `${BASE}/${id}/enqueue`);
}

/** The task's place in the queue, from 1; null when it is not queued. */
export async function queuePosition(client: ApiClient, id: string): Promise<number | null> {
  const body = await client.request<{ position?: number | null } | undefined>("GET", `${BASE}/${id}/queue-position`);
  return body?.position ?? null;
}

/** The task's acceptance bugs in Jira. The portal answers an empty list when Jira cannot be read. */
export function taskBugs(client: ApiClient, id: string): Promise<TaskBug[]> {
  return client.request<TaskBug[]>("GET", `${BASE}/${id}/bugs`);
}

/** The fixes of the task's acceptance bugs. */
export function bugFixes(client: ApiClient, id: string): Promise<BugFix[]> {
  return client.request<BugFix[]>("GET", `${BASE}/${id}/bugfixes`);
}

const fixPath = (id: string, bugKey: string, action: string) => `${BASE}/${id}/bugs/${encodeURIComponent(bugKey)}/${action}`;

/** Retry of a failed fix: back to PENDING, for the portal to run again. The portal answers nothing either way. */
export async function retryBugFix(client: ApiClient, id: string, bugKey: string): Promise<void> {
  await client.request<unknown>("POST", fixPath(id, bugKey, "retry"));
}

/** Rework of a merged fix: a fresh attempt on a new `-rN` branch, guided by `comment` when given. True when there was a fix to rework. */
export async function reworkBugFix(client: ApiClient, id: string, bugKey: string, comment?: string): Promise<boolean> {
  const body = await client.request<{ started?: boolean } | undefined>("POST", fixPath(id, bugKey, "rework"), {
    body: comment === undefined ? {} : { comment },
  });
  return Boolean(body?.started);
}

/**
 * Request changes on a fix: on one being monitored, a session on its pull request guided by `comment`, prepared and
 * launched within the request; on a merged one, a rework with it. True when it started.
 */
export async function requestBugFixChanges(client: ApiClient, id: string, bugKey: string, comment: string): Promise<boolean> {
  const body = await client.request<{ started?: boolean } | undefined>("POST", fixPath(id, bugKey, "request-changes"), {
    body: { comment },
    timeoutMs: SLOW_REQUEST_MS,
  });
  return Boolean(body?.started);
}

/** Full rework of a fix: closes its pull requests and deletes their branches within the request, then queues a fresh attempt. Answers what was left behind. */
export async function fullReworkBugFix(client: ApiClient, id: string, bugKey: string, comment?: string): Promise<string[]> {
  const body = await client.request<{ warnings?: string[] } | undefined>("POST", fixPath(id, bugKey, "full-rework"), {
    body: comment === undefined ? {} : { comment },
    timeoutMs: SLOW_REQUEST_MS,
  });
  return body?.warnings ?? [];
}

/** The logs the task's log replaced, newest first, without their text. */
export function archivedLogs(client: ApiClient, id: string): Promise<ArchivedLogSummary[]> {
  return client.request<ArchivedLogSummary[]>("GET", `${BASE}/${id}/logs`);
}

/** One archived log of the task, with its text. */
export function archivedLog(client: ApiClient, id: string, logId: string): Promise<ArchivedLog> {
  return client.request<ArchivedLog>("GET", `${BASE}/${id}/logs/${encodeURIComponent(logId)}`);
}

/** What the task runs on: its settings snapshot, the engine and model per phase, the prompt templates, the differences with the project and the history of versions. */
export function taskSettings(client: ApiClient, id: string): Promise<TaskSettings> {
  return client.request<TaskSettings>("GET", `${BASE}/${id}/settings`);
}
