import { useAuth } from "../hooks/useAuth";

/**
 * This tab's project out of the person's reach while its page is open — a manager took it away, or it was archived: an API
 * call refused with NO_PROJECT_ACCESS, or a live topic refused. `ProjectScope` listens, reads the person again and, when
 * the project is gone from their list, takes the tab to one they still reach.
 */
type Listener = () => void;

/** The code the server refuses a project out of the person's reach with. */
export const NO_PROJECT_ACCESS = "NO_PROJECT_ACCESS";

/** A refused page makes several calls at once, and its live connection tries again every 5 s: one check in 10 s is enough. */
const QUIET_MS = 10_000;

/**
 * How long a refused live topic is taken for the topic's own refusal, not the project's, once a check found the project
 * in reach: a private chat opened from a link has its topic refused on every reconnect, every 5 s.
 */
const REACHABLE_MS = 5 * 60_000;

const listeners = new Set<Listener>();
let lastSaid = 0;
/** When a check last found each project in the person's reach, in this page. */
const reachableAt = new Map<string, number>();

/** Calls [listener] whenever the tab's project may be out of reach; answers what stops that. */
export function onProjectAccessLost(listener: Listener): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/**
 * Says the tab's project may be out of the person's reach now: an API call was refused for it ("call"), which names the
 * project, or a live topic was refused ("topic"), which may be about the topic alone.
 */
export function projectAccessLost(refused: "call" | "topic"): void {
  const now = Date.now();
  const projectId = useAuth.getState().currentProjectId;
  if (refused === "topic" && projectId && now - (reachableAt.get(projectId) ?? -Infinity) < REACHABLE_MS) return;
  if (now - lastSaid < QUIET_MS) return;
  lastSaid = now;
  listeners.forEach((listener) => listener());
}

/** Says a check found [projectId] still in the person's reach. */
export function projectStillReachable(projectId: string): void {
  reachableAt.set(projectId, Date.now());
}

/**
 * The code the server refuses an organization the person does not belong to with: this tab's organization was taken from
 * them while its page is open (they were removed, or left it in another tab). `OrgScope` listens, reads the person again
 * and, when the organization is gone from their list, takes the tab to one they still belong to.
 */
export const NO_ORGANIZATION_ACCESS = "NO_ORGANIZATION_ACCESS";

const orgListeners = new Set<Listener>();
let orgLastSaid = 0;

/** Calls [listener] whenever the tab's organization may be out of reach; answers what stops that. */
export function onOrgAccessLost(listener: Listener): () => void {
  orgListeners.add(listener);
  return () => {
    orgListeners.delete(listener);
  };
}

/** Says an API call was refused for the tab's organization: the person may no longer belong to it. */
export function orgAccessLost(): void {
  const now = Date.now();
  if (now - orgLastSaid < QUIET_MS) return;
  orgLastSaid = now;
  orgListeners.forEach((listener) => listener());
}

/** The organizations the person left themselves in this page: losing one of them is no news to tell them about. */
const leftOnPurpose = new Set<string>();

/** Says the person is leaving organization [orgId] themselves, from this page. */
export function orgLeft(orgId: string): void {
  leftOnPurpose.add(orgId);
}

/** Whether the person left organization [orgId] themselves, from this page. */
export function wasLeft(orgId: string): boolean {
  return leftOnPurpose.has(orgId);
}
