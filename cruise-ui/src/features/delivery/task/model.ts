import type { NowTone } from "./state";
import type { DeliveryPhase, DeliveryTask, EngineInfo, PhaseRunnerInfo, PhaseStatus, QaAgentVerdict } from "../api";

export const PHASES: DeliveryPhase[] = [
  "RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT", "DONE",
];

/** The QA group, mirroring PhaseGroup.QA on the server — every "is this task in QA?" check reads this. */
export const QA_PHASES: DeliveryPhase[] = ["PREPARATION", "TESTING", "TEST_RESULT"];
export const isQaPhase = (p: DeliveryPhase) => QA_PHASES.includes(p);

/** The phases Expert mode applies to: the ones an agent session runs. */
export const EXPERT_PHASES: DeliveryPhase[] = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW"];

/** The badge under the phase a QA agent reported on. */
export const qaVerdictLabel: Record<QaAgentVerdict, string> = {
  PASSED: "agent passed",
  FAILED: "agent failed",
  NEED_HUMAN: "handed to people",
  NEED_CLARIFICATION: "agent asked",
};
export const qaVerdictStyle: Record<QaAgentVerdict, string> = {
  PASSED: "bg-green-100 text-green-700",
  FAILED: "bg-red-100 text-red-700",
  NEED_HUMAN: "bg-amber-100 text-amber-700",
  NEED_CLARIFICATION: "bg-blue-100 text-blue-700",
};

export const statusColors: Record<PhaseStatus, string> = {
  PENDING: "bg-gray-100 text-gray-700",
  RUNNING: "bg-blue-100 text-blue-700",
  WAITING_APPROVAL: "bg-yellow-100 text-yellow-700",
  COMPLETED: "bg-green-100 text-green-700",
  FAILED: "bg-red-100 text-red-700",
};

export const statusLabels: Record<PhaseStatus, string> = {
  PENDING: "Pending",
  RUNNING: "Running",
  WAITING_APPROVAL: "Awaiting Approval",
  COMPLETED: "Completed",
  FAILED: "Failed",
};

/**
 * The portal accepted a start and is still preparing it on a worker — Jira, the workspaces, the documents. The phase is
 * RUNNING, but no session runs yet, so nothing has produced output for the idle badge to time.
 */
export const isPreparing = (t: Pick<DeliveryTask, "phaseStatus" | "preparingSince">) => t.phaseStatus === "RUNNING" && !!t.preparingSince;

/**
 * The review was approved and the portal is working out Notes for QA and Migration config before it moves the task on —
 * RUNNING, but no phase of the task runs.
 */
export const isHandingOver = (t: Pick<DeliveryTask, "phaseStatus" | "jiraHandover">) =>
  t.phaseStatus === "RUNNING" && t.jiraHandover?.state === "RUNNING";

/** The phase the task runs after the current one, skipped phases left out; DONE after the last. */
export function nextPhase(t: Pick<DeliveryTask, "phase" | "phases">): DeliveryPhase {
  const at = PHASES.indexOf(t.phase);
  return PHASES.slice(at + 1).find((p) => p === "DONE" || t.phases.includes(p)) ?? "DONE";
}

/** Whether [phase] of the task has a start time: it ran, or runs now. */
export const phaseStarted = (t: Pick<DeliveryTask, "phaseTimings">, phase: DeliveryPhase) =>
  t.phaseTimings.some((x) => x.phase === phase && x.startedAt !== null);

/**
 * How long ago [iso] was: "just now", "4 min ago", "2 h ago", "3 d ago"; "never" for none. A pull request's approvals are a
 * snapshot the review monitor writes every few minutes, so a bare "0/1" cannot be told from one nobody approved without it.
 */
export function checkedAgo(iso: string | null): string {
  if (!iso) return "never";
  const then = new Date(iso).getTime();
  if (Number.isNaN(then)) return "";
  const mins = Math.max(0, Math.round((Date.now() - then) / 60_000));
  if (mins < 1) return "just now";
  if (mins < 60) return `${mins} min ago`;
  const hrs = Math.round(mins / 60);
  return hrs < 24 ? `${hrs} h ago` : `${Math.round(hrs / 24)} d ago`;
}

export function formatTimeShort(iso: string): string {
  const d = new Date(iso);
  const now = new Date();
  const sameDay = d.toDateString() === now.toDateString();
  const hh = d.getHours().toString().padStart(2, "0");
  const mm = d.getMinutes().toString().padStart(2, "0");
  if (sameDay) return `${hh}:${mm}`;
  const day = d.getDate().toString().padStart(2, "0");
  const month = (d.getMonth() + 1).toString().padStart(2, "0");
  return `${day}.${month} ${hh}:${mm}`;
}

/** "09.10" — the day of [iso], for the Progress groups' dates. */
export function formatDay(iso: string): string {
  const d = new Date(iso);
  return `${d.getDate().toString().padStart(2, "0")}.${(d.getMonth() + 1).toString().padStart(2, "0")}`;
}

export function formatDuration(startIso: string, endIso: string | null): string | null {
  if (!startIso || !endIso) return null;
  const ms = new Date(endIso).getTime() - new Date(startIso).getTime();
  if (ms < 0) return null;
  const s = Math.round(ms / 1000);
  if (s < 60) return `${s}s`;
  const m = Math.round(s / 60);
  if (m < 60) return `${m}m`;
  const h = Math.floor(m / 60);
  if (h < 24) {
    const rem = m % 60;
    return rem === 0 ? `${h}h` : `${h}h ${rem}m`;
  }
  const d = Math.floor(h / 24);
  const remH = h % 24;
  return remH === 0 ? `${d}d` : `${d}d ${remH}h`;
}

/** The sentence behind a phase's runner: where it ran, how it ended, and — for a local run — on which engine. */
export function phaseRunnerHint(runner: PhaseRunnerInfo, engines: EngineInfo[]): string {
  if (runner.executor === "LOCAL") {
    const engine = runner.engine ? (engines.find((e) => e.id === runner.engine)?.displayName ?? runner.engine) : null;
    const where = `on this server${engine ? ` (${engine})` : ""}`;
    switch (runner.state) {
      case "RUNNING":
        return `Running ${where}.`;
      case "FAILED":
        return `Ran ${where} and failed.`;
      case "ABANDONED":
        return `Ran ${where} and was stopped before it finished.`;
      default:
        return `Ran ${where}.`;
    }
  }
  const agent = runner.agent ?? runner.requiredAgent ?? "An external agent";
  switch (runner.state) {
    case "PENDING":
      return runner.requiredAgent
        ? `Queued for ${runner.requiredAgent} — it has not taken the work yet.`
        : "Queued for whichever external agent takes it first — nobody has yet.";
    case "CLAIMED":
      return `${agent} is running it on its own machine.`;
    case "FAILED":
      return `${agent} ran it on its own machine and reported a failure.`;
    case "ABANDONED":
      return `${agent}'s run was taken back before it finished.`;
    default:
      return `${agent} ran it on its own machine.`;
  }
}

/** Who ran a phase, in a word or two: `Local`, the agent's name, or `<agent> · queued`. */
export function runnerName(runner: PhaseRunnerInfo): string {
  if (runner.executor === "LOCAL") return "Local";
  if (runner.state === "PENDING") return `${runner.requiredAgent ?? "any agent"} · queued`;
  return runner.agent ?? runner.requiredAgent ?? "external";
}

/** Who runs it, once the phase has started: "ran on this server", "ran on Forge (owner@…)", "queued for Forge". */
export function ranByText(runner: PhaseRunnerInfo, agents: { name: string; ownerEmail: string }[]): string {
  if (runner.executor === "LOCAL") return runner.state === "RUNNING" ? "running on this server" : "ran on this server";
  if (runner.state === "PENDING") return `queued for ${runner.requiredAgent ?? "any external agent"}`;
  const name = runner.agent ?? runner.requiredAgent ?? "an external agent";
  const owner = agents.find((a) => a.name === name)?.ownerEmail;
  return `${runner.state === "CLAIMED" ? "running on" : "ran on"} ${name}${owner ? ` (${owner})` : ""}`;
}

/** How Who runs it names a stored executor: `local`, `external` or `external:<agent>`. */
export function executorLabel(value: string): string {
  if (value === "local") return "this server";
  if (value === "external") return "any external agent";
  return value.startsWith("external:") ? value.slice("external:".length) : value;
}

/** "PR #1255" from a pull request's address. */
export const prLabel = (url: string) => url.replace(/.*\/pull\//, "PR #");

/** How a merge from Cruise names the project's method. */
export function mergeMethodName(method: DeliveryTask["mergeMethod"]): string {
  return method === "MERGE" ? "merge commit" : method === "REBASE" ? "rebase" : "squash";
}

/** The pill after the key: the Now band's colour and words, so the header says the state at a glance. */
export const PILL: Record<NowTone, string> = {
  blue: "bg-blue-100 text-blue-700",
  amber: "bg-amber-100 text-amber-800",
  red: "bg-red-100 text-red-700",
  gray: "bg-gray-100 text-gray-700",
  green: "bg-green-100 text-green-700",
};

