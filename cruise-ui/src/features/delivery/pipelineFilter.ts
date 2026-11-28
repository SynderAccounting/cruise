import type { DeliveryPhase, PhaseGroupKey, PhaseStatus } from "./api";
import { projectPath } from "@/shared/routes";

/** Selected values per filter field. An empty array means the field is inactive (matches everything). */
export interface PipelineFilterState {
  phase: DeliveryPhase[];
  /** Stages of the pipeline; ANDed with [phase], so picking both narrows to the overlap. */
  group: PhaseGroupKey[];
  pipelineStatus: PhaseStatus[];
  jiraStatus: string[];
  issueType: string[];
  repo: string[];
  /** Free text matched against the issue key and the summary. */
  search: string;
  /** Only tasks assigned to (or started by) me. On by default. */
  mineOnly: boolean;
  /** Only tasks waiting in the auto-start queue — what the Dashboard's Queued card counts. */
  queuedOnly: boolean;
  /**
   * Only tasks completed on these days (UTC): a month as `YYYY-MM`, or days as `YYYY-MM-DD..YYYY-MM-DD`, both included — what
   * a month or a week of the Dashboard's "Over time" counts and links to. Empty means the field is inactive.
   */
  completed: string;
}

/** Nothing selected and nothing hidden — what "Clear filters" and the Dashboard deep links mean. */
export const EMPTY_PIPELINE_FILTERS: PipelineFilterState = {
  phase: [],
  group: [],
  pipelineStatus: [],
  jiraStatus: [],
  issueType: [],
  repo: [],
  search: "",
  mineOnly: false,
  queuedOnly: false,
  completed: "",
};

/** Options offered per field, built by the caller from the loaded tasks. */
export interface PipelineFilterOptions {
  phase: { value: DeliveryPhase; label: string }[];
  group: { value: PhaseGroupKey; label: string }[];
  pipelineStatus: { value: PhaseStatus; label: string }[];
  jiraStatus: { value: string; label: string }[];
  issueType: { value: string; label: string }[];
  repo: { value: string; label: string }[];
}

/** The columns the pipeline table can be ordered by — mirrors the server's whitelist. */
export type DeliverySortKey = "created" | "assignee" | "phase" | "status";

export interface DeliverySort {
  key: DeliverySortKey;
  dir: "asc" | "desc";
}

/** What the list has always been: newest first. */
export const DEFAULT_DELIVERY_SORT: DeliverySort = { key: "created", dir: "desc" };

const SORT_KEYS: readonly DeliverySortKey[] = ["created", "assignee", "phase", "status"];

/** Parse the sort back from URL params. Permissive: anything unrecognized means the default. */
export function sortFromSearchParams(params: URLSearchParams): DeliverySort {
  const key = params.get("sort") as DeliverySortKey | null;
  return {
    key: key && SORT_KEYS.includes(key) ? key : DEFAULT_DELIVERY_SORT.key,
    dir: params.get("dir") === "asc" ? "asc" : "desc",
  };
}

/** Write a non-default sort into [params] — the default stays out of the URL, the way mineOnly's ON does. */
export function sortToSearchParams(sort: DeliverySort, params: URLSearchParams): void {
  if (sort.key === DEFAULT_DELIVERY_SORT.key && sort.dir === DEFAULT_DELIVERY_SORT.dir) return;
  params.set("sort", sort.key);
  params.set("dir", sort.dir);
}

/** True when at least one field narrows the list. */
export function hasActiveFilters(f: PipelineFilterState): boolean {
  return (
    f.phase.length > 0 ||
    f.group.length > 0 ||
    f.pipelineStatus.length > 0 ||
    f.jiraStatus.length > 0 ||
    f.issueType.length > 0 ||
    f.repo.length > 0 ||
    f.search.trim() !== "" ||
    f.mineOnly ||
    f.queuedOnly ||
    f.completed !== ""
  );
}

/** A well-formed `YYYY-MM`, or `YYYY-MM-DD..YYYY-MM-DD`. Anything else would only earn a 400 from the server, so it never leaves the URL parser. */
const MONTH_PATTERN = /^\d{4}-(0[1-9]|1[0-2])$/;
const DAYS_PATTERN = /^\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])\.\.\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])$/;

/** `2026-09` → `Sep 2026`; `2026-07-15..2026-10-31` → `15 Jul – 31 Oct 2026` — the Completed filter's chip. */
export function completedLabel(value: string): string {
  if (MONTH_PATTERN.test(value)) {
    const [year, m] = value.split("-").map(Number);
    return new Date(Date.UTC(year, m - 1, 1)).toLocaleString("en-US", { month: "short", year: "numeric", timeZone: "UTC" });
  }
  const [from, to] = value.split("..");
  return rangeLabel(from, to);
}

const SHORT_MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** `2026-07-15`, `2026-10-31` → `15 Jul – 31 Oct 2026`; one day is that day; two years each have their own. */
export function rangeLabel(from: string, to: string): string {
  // Spelled here rather than by the browser, which writes September "Sept" in some languages and "Sep" in others.
  const date = (iso: string, withYear: boolean) => {
    const [y, m, d] = iso.split("-").map(Number);
    return `${d} ${SHORT_MONTHS[m - 1]}${withYear ? ` ${y}` : ""}`;
  };
  if (from === to) return date(to, true);
  return `${date(from, from.slice(0, 4) !== to.slice(0, 4))} – ${date(to, true)}`;
}

/**
 * The same filters as query params for `GET /api/delivery/page`, plus the page window.
 *
 * Filtering, search and "mine" all run server-side: slicing a page out of a client-side-filtered list would
 * show rows from the wrong set. [myDisplayName] goes along because Jira reports an assignee by display name
 * while the principal only carries an email.
 */
export function toServerQuery(
  f: PipelineFilterState,
  page: number,
  size: number,
  myDisplayName: string | null,
  sort: DeliverySort = DEFAULT_DELIVERY_SORT,
): URLSearchParams {
  const params = new URLSearchParams();
  params.set("sort", sort.key);
  params.set("dir", sort.dir);
  f.phase.forEach((v) => params.append("phase", v));
  f.group.forEach((v) => params.append("group", v));
  f.pipelineStatus.forEach((v) => params.append("pipelineStatus", v));
  f.jiraStatus.forEach((v) => params.append("jiraStatus", v));
  f.issueType.forEach((v) => params.append("issueType", v));
  f.repo.forEach((v) => params.append("repo", v));
  if (f.search.trim()) params.set("q", f.search.trim());
  if (f.queuedOnly) params.set("queued", "true");
  if (f.completed) params.set("completed", f.completed);
  params.set("mine", String(f.mineOnly));
  if (f.mineOnly && myDisplayName) params.set("mineName", myDisplayName);
  params.set("page", String(Math.max(0, page - 1))); // the UI counts from 1, the server from 0
  params.set("size", String(size));
  return params;
}

/**
 * Serialize active filters as URL query params (one repeated key per value; empty fields omitted).
 * `mineOnly` is the exception: it defaults to ON, so only its OFF state needs writing down.
 */
export function filtersToSearchParams(f: PipelineFilterState): URLSearchParams {
  const params = new URLSearchParams();
  f.phase.forEach((v) => params.append("phase", v));
  f.group.forEach((v) => params.append("group", v));
  f.pipelineStatus.forEach((v) => params.append("pipelineStatus", v));
  f.jiraStatus.forEach((v) => params.append("jiraStatus", v));
  f.issueType.forEach((v) => params.append("issueType", v));
  f.repo.forEach((v) => params.append("repo", v));
  if (f.search.trim()) params.set("q", f.search.trim());
  if (f.queuedOnly) params.set("queued", "1");
  if (f.completed) params.set("completed", f.completed);
  if (!f.mineOnly) params.set("mine", "0");
  return params;
}

/** Parse filter state back from URL query params. Permissive: an unknown value simply matches no task. */
export function filtersFromSearchParams(params: URLSearchParams): PipelineFilterState {
  const completed = params.get("completed") ?? "";
  return {
    phase: params.getAll("phase") as DeliveryPhase[],
    group: params.getAll("group") as PhaseGroupKey[],
    pipelineStatus: params.getAll("pipelineStatus") as PhaseStatus[],
    jiraStatus: params.getAll("jiraStatus"),
    issueType: params.getAll("issueType"),
    repo: params.getAll("repo"),
    search: params.get("q") ?? "",
    queuedOnly: params.get("queued") === "1",
    completed: MONTH_PATTERN.test(completed) || DAYS_PATTERN.test(completed) ? completed : "",
    // Absent means "not said" → the default; only an explicit mine=0 turns it off.
    mineOnly: params.get("mine") !== "0",
  };
}

/**
 * Build a link to project [projectKey]'s task list pre-filtered by a partial filter (used by the Dashboard entry points).
 * Starts from EMPTY, so a link keeps the meaning of the number it was built from instead of being scoped to one person.
 */
export function pipelineFilterHref(org: string, projectKey: string, partial: Partial<PipelineFilterState>): string {
  return projectPath(org, projectKey, "delivery", filtersToSearchParams({ ...EMPTY_PIPELINE_FILTERS, ...partial }).toString());
}
