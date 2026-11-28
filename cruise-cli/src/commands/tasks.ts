import type { Command } from "commander";
import type { Query } from "../api/http.js";
import type { DeliveryTaskPageResponse, DeliveryTaskResponse, UserResponse } from "../api/types.js";
import { createContext, printJson, type GlobalOptions } from "../context.js";
import { CliError } from "../errors.js";
import { renderTable } from "../render/table.js";
import { localPart, ownerOf, PHASE_ORDER } from "../render/task.js";
import { relative } from "../render/time.js";

export type TasksOptions = {
  all?: boolean;
  phase?: string[];
  status?: string[];
  group?: string[];
  q?: string;
  size: string;
  page: string;
  sort: string;
  dir: string;
};

const SORTS = ["created", "assignee", "phase", "status"];
const DIRECTIONS = ["asc", "desc"];
const STATUSES = ["PENDING", "RUNNING", "WAITING_APPROVAL", "COMPLETED", "FAILED"];
const GROUPS = ["ANALYSIS", "DEVELOPMENT", "QA"];

/** Upper-cases `values` (the portal matches enum names exactly) and rejects any that fall outside `allowed` before a request goes out. */
function checkedEnum(values: string[] | undefined, flag: string, allowed: string[]): string[] | undefined {
  if (!values) return undefined;
  const upper = values.map((value) => value.toUpperCase());
  if (upper.some((value) => !allowed.includes(value))) throw new CliError(`--${flag} must be one of ${allowed.join(", ")}`);
  return upper;
}

/** Flags -> the parameters of GET /api/delivery/page (its pages start at 0, the flag at 1). `mineName` mirrors the web UI: sent only when the task list is scoped to "mine" and a display name is known. */
export function tasksQuery(opts: TasksOptions, mineName?: string): Query {
  const size = Number(opts.size);
  const page = Number(opts.page);
  if (!Number.isInteger(size) || size < 1 || size > 200) throw new CliError("--size must be a whole number between 1 and 200");
  if (!Number.isInteger(page) || page < 1) throw new CliError("--page must be 1 or more");
  if (!SORTS.includes(opts.sort)) throw new CliError(`--sort must be ${SORTS.slice(0, -1).join(", ")} or ${SORTS.at(-1)}`);
  if (!DIRECTIONS.includes(opts.dir)) throw new CliError("--dir must be asc or desc");
  const phase = checkedEnum(opts.phase, "phase", PHASE_ORDER);
  const pipelineStatus = checkedEnum(opts.status, "status", STATUSES);
  const group = checkedEnum(opts.group, "group", GROUPS);
  const mine = !opts.all;
  return {
    mine,
    size,
    page: page - 1,
    sort: opts.sort,
    dir: opts.dir,
    phase,
    pipelineStatus,
    group,
    q: opts.q,
    ...(mine && mineName ? { mineName } : {}),
  };
}

export interface RenderTasksOptions {
  mine: boolean;
  size: number;
  width?: number;
  now?: number;
}

export function renderTasks(result: DeliveryTaskPageResponse, { mine, size, width, now = Date.now() }: RenderTasksOptions): string {
  if (result.items.length === 0 && result.totalElements > 0) {
    return `Page ${result.page + 1} is past the end: ${result.totalElements} tasks on ${result.totalPages} page(s).`;
  }
  if (result.items.length === 0) {
    return mine ? "No tasks match.\nOnly your tasks are listed; add --all to see everyone's." : "No tasks match.";
  }
  const table = renderTable<DeliveryTaskResponse>(
    [
      { header: "KEY", value: (t) => t.issueKey },
      { header: "PHASE", value: (t) => t.phase },
      { header: "STATUS", value: (t) => t.phaseStatus },
      { header: "OWNER", value: (t) => localPart(ownerOf(t)) },
      { header: "JIRA", value: (t) => t.jiraStatus ?? "unknown" },
      { header: "UPDATED", value: (t) => relative(t.lastActivityAt ?? t.updatedAt, now) },
      { header: "SUMMARY", value: (t) => t.summary ?? "" },
    ],
    result.items,
    { width },
  );
  if (result.totalPages <= 1) return table;
  const first = result.page * size + 1;
  const last = first + result.items.length - 1;
  const footer = `Showing ${first}-${last} of ${result.totalElements} (page ${result.page + 1} of ${result.totalPages}).`;
  const more = result.page + 1 < result.totalPages ? ` Use --page ${result.page + 2} for more.` : "";
  return `${table}\n${footer}${more}`;
}

const collect = (value: string, previous: string[] = []) => [...previous, value];

export function registerTasks(program: Command): void {
  program
    .command("tasks")
    .description("List delivery tasks (yours by default)")
    .option("--all", "include everyone's tasks")
    .option("--phase <PHASE>", `filter by phase (${PHASE_ORDER.join(", ")}), repeatable`, collect)
    .option("--status <STATUS>", "PENDING, RUNNING, WAITING_APPROVAL, COMPLETED or FAILED; repeatable", collect)
    .option("--group <GROUP>", "ANALYSIS, DEVELOPMENT or QA; repeatable", collect)
    .option("-q, --q <text>", "search the issue key and summary")
    .option("--size <n>", "rows per page (1-200)", "50")
    .option("--page <n>", "page number, starting at 1", "1")
    .option("--sort <field>", "created, assignee, phase or status", "created")
    .option("--dir <direction>", "asc or desc", "desc")
    .action(async (opts: TasksOptions, command: Command) => {
      tasksQuery(opts); // validate the flags before any request goes out
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      let mineName: string | undefined;
      if (!opts.all) {
        const me = await ctx.client.request<UserResponse>("GET", "/api/auth/me");
        mineName = [me.firstName, me.lastName].filter(Boolean).join(" ") || undefined;
      }
      const query = tasksQuery(opts, mineName);
      const result = await ctx.client.request<DeliveryTaskPageResponse>("GET", "/api/delivery/page", { query });
      if (ctx.json) {
        printJson(ctx, result);
        return;
      }
      const width = process.stdout.isTTY ? process.stdout.columns : undefined;
      ctx.out(renderTasks(result, { mine: !opts.all, size: query.size as number, width, now: ctx.client.portalNow() }));
    });
}
