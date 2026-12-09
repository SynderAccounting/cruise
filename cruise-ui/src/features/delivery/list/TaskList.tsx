import { useRef } from "react";
import { Link, useNavigate } from "react-router-dom";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { AlertTriangle, ArrowDown, ArrowUp, ArrowUpDown, MoreHorizontal, Trash2 } from "lucide-react";
import type { DeliveryPhase, DeliveryTask } from "../api";
import { phaseLabels } from "../phaseLabels";
import type { DeliverySort, DeliverySortKey } from "../pipelineFilter";
import { cn } from "@/shared/ui/utils";
import { ExternalRunChip, IdleBadge, SourceBadge, StatusPill, TaskKeyLabel } from "../task/parts";
import { isPreparing, isQaPhase } from "../task/model";
import { useOrganizationPhases } from "@/features/organization/hooks";

/**
 * The phases as dots — green done, blue current, grey ahead — and the current phase's name. The dots are the phases the
 * organization has: without QA, those up to Review. A task found in a phase it has not is shown past the last dot.
 */
function PhaseProgress({ phase }: { phase: DeliveryPhase }) {
  const phases = useOrganizationPhases();
  const at = phases.indexOf(phase);
  const currentIdx = at === -1 ? phases.length - 1 : at;
  return (
    <span className="inline-flex items-center gap-2 whitespace-nowrap text-xs text-fg-2">
      <span role="img" aria-label={`${phaseLabels[phase]}, phase ${Math.min(currentIdx + 1, phases.length - 1)} of ${phases.length - 1}`} className="inline-flex items-center gap-[3px]">
        {phases.slice(0, -1).map((p, i) => (
          <span key={p} className={cn("h-[7px] w-[7px] rounded-full", i < currentIdx ? "bg-green-500" : i === currentIdx ? "bg-blue-500" : "bg-gray-300")} />
        ))}
      </span>
      {phaseLabels[phase]}
    </span>
  );
}

/** A task's repositories: [limit] of them and +N. An empty set is a blocker — nothing that touches code can run. */
function RepoChips({ repos, limit }: { repos: string[]; limit?: number }) {
  if (repos.length === 0) {
    return (
      <span
        className="inline-flex items-center gap-1 rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-medium text-amber-800"
        title="No repositories are set for this task — phases that touch code cannot run. Open the task to pick them."
      >
        <AlertTriangle className="h-3 w-3" aria-hidden="true" /> No repos
      </span>
    );
  }
  const shown = limit ? repos.slice(0, limit) : repos;
  return (
    <>
      {shown.map((repo) => (
        <span key={repo} className="rounded bg-gray-100 px-1.5 py-0.5 font-mono text-[10px] text-gray-600" title={repo}>
          {repo}
        </span>
      ))}
      {limit && repos.length > limit && (
        <span className="rounded bg-gray-100 px-1.5 py-0.5 text-[10px] text-gray-600" title={repos.slice(limit).join(", ")}>
          +{repos.length - limit}
        </span>
      )}
    </>
  );
}

/** What a task's status carries besides its pill: a stop for a person, idle time, the external run, Jira ahead, a QA deploy that needs a person. */
function StatusChips({ task }: { task: DeliveryTask }) {
  return (
    <>
      {(task.needsHuman?.length ?? 0) > 0 && task.phase !== "DONE" && (
        <span
          className="rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-medium text-amber-800"
          title={`Cruise stopped for a person: ${(task.needsHuman ?? []).map((flag) => flag.title).join("; ")} — open the task to decide.`}
        >
          Needs a person
        </span>
      )}
      {task.phaseStatus === "RUNNING" && !isPreparing(task) && <IdleBadge since={task.lastActivityAt ?? task.updatedAt} />}
      {task.externalRun && <ExternalRunChip run={task.externalRun} />}
      {task.jiraAheadStatus && (
        <span
          className="rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-medium text-amber-800"
          title={`Jira is already at "${task.jiraAheadStatus}" while the portal is still on ${phaseLabels[task.phase]} — open the task to approve the phase.`}
        >
          Jira ahead
        </span>
      )}
      {isQaPhase(task.phase) && (task.qaAutoDeployStatus === "FAILED" || task.qaAutoDeployStatus === "SKIPPED") && (
        <span className="rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-medium text-amber-800" title={task.qaAutoDeployNote ?? undefined}>
          QA deploy needs you
        </span>
      )}
    </>
  );
}

const created = (task: DeliveryTask) => (task.createdAt ? new Date(task.createdAt).toLocaleDateString() : "—");

/** A header cell that orders the list. The inactive columns show a faint two-way arrow so they read as clickable. */
function SortableTh({ label, sortKey, sort, onSort, className }: { label: string; sortKey: DeliverySortKey; sort: DeliverySort; onSort: (key: DeliverySortKey) => void; className?: string }) {
  const active = sort.key === sortKey;
  const Icon = !active ? ArrowUpDown : sort.dir === "asc" ? ArrowUp : ArrowDown;
  return (
    <th scope="col" aria-sort={active ? (sort.dir === "asc" ? "ascending" : "descending") : undefined} className={cn("px-3 py-3 text-left font-medium text-gray-600", className)}>
      <button type="button" onClick={() => onSort(sortKey)} title={`Sort by ${label.toLowerCase()}`} className="inline-flex items-center gap-1 hover:text-gray-900">
        {label}
        <Icon className={cn("h-3 w-3", active ? "text-blue-700" : "text-gray-300")} aria-hidden="true" />
      </button>
    </th>
  );
}

/** ⋯ of a row: Delete task. The dialog opens after the menu has given its focus back, which then returns to ⋯. */
function RowMenu({ task, onDelete }: { task: DeliveryTask; onDelete: (task: DeliveryTask, from: HTMLElement | null) => void }) {
  const button = useRef<HTMLButtonElement>(null);
  return (
    <DropdownMenu.Root>
      <DropdownMenu.Trigger asChild>
        <button
          ref={button}
          type="button"
          aria-label={`More actions for ${task.issueKey}`}
          onClick={(e) => e.stopPropagation()}
          className="grid h-8 w-8 place-items-center rounded-lg text-gray-500 hover:bg-gray-100 hover:text-gray-900 data-[state=open]:bg-gray-100"
        >
          <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
        </button>
      </DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        <DropdownMenu.Content
          align="end"
          sideOffset={6}
          collisionPadding={8}
          onClick={(e) => e.stopPropagation()}
          className={cn("z-50 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg", task.actionRefusal ? "w-64" : "w-44")}
        >
          {/* Inert with why while the server says you may not act on the task — its reason under the label. */}
          <DropdownMenu.Item
            disabled={!!task.actionRefusal}
            title={task.actionRefusal ?? undefined}
            className="flex min-h-9 cursor-default select-none flex-wrap items-center gap-x-2.5 rounded-md px-2 py-1.5 text-[13px] text-red-700 outline-none data-[disabled]:opacity-60 data-[highlighted]:bg-red-50"
            onSelect={() => requestAnimationFrame(() => setTimeout(() => onDelete(task, button.current), 0))}
          >
            <Trash2 className="h-4 w-4" aria-hidden="true" /> Delete task…
            {task.actionRefusal && <span className="basis-full text-xs text-muted">{task.actionRefusal}</span>}
          </DropdownMenu.Item>
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  );
}

/**
 * The task list: a table that fits its width — Type and Created leave their columns for a line under the title
 * below 64rem, and nothing scrolls sideways — and a card per task below 40rem, the whole card opening the task.
 */
export function TaskList({
  tasks,
  href,
  jiraHref,
  sort,
  onSort,
  onDelete,
}: {
  tasks: DeliveryTask[];
  href: (task: DeliveryTask) => string;
  jiraHref: (key: string) => string | undefined;
  sort: DeliverySort;
  onSort: (key: DeliverySortKey) => void;
  onDelete: (task: DeliveryTask, from: HTMLElement | null) => void;
}) {
  const navigate = useNavigate();
  return (
    <div className="@container">
      {/* Cards, below 40rem. */}
      <ul className="flex flex-col gap-2.5 @[40rem]:hidden">
        {tasks.map((task) => (
          <li key={task.id}>
            <Link to={href(task)} className="flex flex-col gap-2 rounded-xl border border-border bg-surface px-4 py-3.5 text-fg hover:border-border-strong">
              <span className="flex min-w-0 items-center gap-1.5">
                {/* Not the Jira link of the table: a card is one link already. */}
                <span className="shrink-0 font-mono text-[13px] font-semibold text-link">{task.issueKey}</span>
                <SourceBadge task={task} />
                <span className="flex-1" />
                <StatusPill task={task} className="max-w-[55%] truncate" />
              </span>
              <span className="line-clamp-2 text-[15px] font-semibold leading-[21px]">{task.summary || task.issueKey}</span>
              <span className="flex flex-wrap items-center gap-x-2 gap-y-1.5">
                <PhaseProgress phase={task.phase} />
                <span className="text-border-strong" aria-hidden="true">
                  ·
                </span>
                <RepoChips repos={task.repoTargets.map((rt) => rt.repo)} limit={2} />
              </span>
              <span className="flex flex-wrap items-center gap-x-2 gap-y-1.5 text-xs text-faint">
                <span>{task.assignee ?? "No assignee"}</span>
                {task.issueType && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>{task.issueType}</span>
                  </>
                )}
                <span aria-hidden="true">·</span>
                <span>{created(task)}</span>
                <StatusChips task={task} />
              </span>
            </Link>
          </li>
        ))}
      </ul>

      {/* The table, from 40rem; Type and Created get columns of their own from 64rem. */}
      <div className="hidden overflow-hidden rounded-xl border border-border bg-surface @[40rem]:block">
        <table className="w-full table-fixed text-sm">
          <thead>
            <tr className="border-b border-gray-200 bg-gray-50">
              <th scope="col" className="px-4 py-3 text-left font-medium text-gray-600">
                Issue
              </th>
              <SortableTh label="Assignee" sortKey="assignee" sort={sort} onSort={onSort} className="w-[7rem] @[64rem]:w-[8.5rem]" />
              <th scope="col" className="hidden w-[7rem] px-3 py-3 text-left font-medium text-gray-600 @[64rem]:table-cell">
                Type
              </th>
              <SortableTh label="Phase" sortKey="phase" sort={sort} onSort={onSort} className="w-[8.5rem] @[64rem]:w-[9.5rem]" />
              <SortableTh label="Status" sortKey="status" sort={sort} onSort={onSort} className="w-[9rem] @[64rem]:w-[9.5rem]" />
              <SortableTh label="Created" sortKey="created" sort={sort} onSort={onSort} className="hidden w-[6rem] @[64rem]:table-cell" />
              <th scope="col" className="w-[3rem] px-3 py-3 @[64rem]:w-[3.5rem]">
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {tasks.map((task) => (
              <tr key={task.id} className="cursor-pointer border-b border-gray-100 transition-colors last:border-b-0 hover:bg-blue-50" onClick={() => navigate(href(task))}>
                <td className="px-4 py-3 align-top">
                  <div className="flex min-w-0 items-center gap-1.5">
                    <TaskKeyLabel task={task} jiraHref={jiraHref(task.issueKey)} className="shrink-0 font-mono font-medium" />
                    <SourceBadge task={task} />
                    {/* One line beside the key on a wide table; two lines under it on a narrow one. */}
                    <Link
                      to={href(task)}
                      onClick={(e) => e.stopPropagation()}
                      title={task.summary ?? undefined}
                      className="hidden min-w-0 truncate text-gray-500 hover:underline @[64rem]:block"
                    >
                      {task.summary || task.issueKey}
                    </Link>
                  </div>
                  <Link to={href(task)} onClick={(e) => e.stopPropagation()} className="mt-0.5 line-clamp-2 text-fg hover:underline @[64rem]:hidden">
                    {task.summary || task.issueKey}
                  </Link>
                  <div className="mt-1.5 flex flex-wrap items-center gap-1">
                    <span className="mr-1 text-xs text-faint @[64rem]:hidden">
                      {[task.issueType, created(task)].filter(Boolean).join(" · ")}
                    </span>
                    <RepoChips repos={task.repoTargets.map((rt) => rt.repo)} limit={3} />
                  </div>
                </td>
                <td className="px-3 py-3 align-top">
                  {task.assignee ? (
                    <span className="block truncate text-gray-700" title={task.assigneeEmail ?? task.assignee}>
                      {task.assignee}
                    </span>
                  ) : (
                    <span className="text-gray-400">—</span>
                  )}
                </td>
                <td className="hidden px-3 py-3 align-top @[64rem]:table-cell">
                  {task.issueType ? (
                    <span className="block truncate text-xs text-gray-600" title={task.issueType}>
                      {task.issueType}
                    </span>
                  ) : (
                    <span className="text-gray-400">—</span>
                  )}
                </td>
                <td className="px-3 py-3 align-top">
                  <PhaseProgress phase={task.phase} />
                </td>
                <td className="px-3 py-3 align-top">
                  <div className="flex flex-col items-start gap-1">
                    <StatusPill task={task} className="max-w-full truncate" />
                    <StatusChips task={task} />
                  </div>
                </td>
                <td className="hidden px-3 py-3 align-top text-xs text-gray-500 @[64rem]:table-cell">{created(task)}</td>
                <td className="px-3 py-2 text-right align-top" onClick={(e) => e.stopPropagation()}>
                  <RowMenu task={task} onDelete={onDelete} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

/** Paging: the range and Prev / Next — 44 px on a phone, where Per page lives in the Filters sheet. */
export function Pager({
  page,
  totalPages,
  pageSize,
  total,
  phone,
  onPage,
  onPageSize,
}: {
  page: number;
  totalPages: number;
  pageSize: number;
  total: number;
  phone: boolean;
  onPage: (page: number) => void;
  onPageSize: (size: number) => void;
}) {
  const button = cn(
    "rounded-lg border border-border-strong bg-surface font-medium text-fg-2 hover:bg-sunken disabled:opacity-40",
    phone ? "h-11 px-4 text-sm" : "h-8 px-2.5 text-xs",
  );
  return (
    <div className="mt-3 flex flex-wrap items-center gap-3 text-sm text-muted">
      <span>
        {(page - 1) * pageSize + 1}–{Math.min(page * pageSize, total)} of {total}
      </span>
      <div className="ml-auto flex items-center gap-2">
        {!phone && (
          <label className="flex items-center gap-1.5 text-xs text-faint">
            Per page
            <select value={pageSize} onChange={(e) => onPageSize(Number(e.target.value))} className="rounded border border-border bg-surface px-1.5 py-1 text-xs text-fg-2">
              {[10, 25, 50, 100].map((n) => (
                <option key={n} value={n}>
                  {n}
                </option>
              ))}
            </select>
          </label>
        )}
        <button type="button" onClick={() => onPage(page - 1)} disabled={page <= 1} className={button}>
          ‹ Prev
        </button>
        <span className="text-xs text-faint">
          Page {page} of {totalPages}
        </span>
        <button type="button" onClick={() => onPage(page + 1)} disabled={page >= totalPages} className={button}>
          Next ›
        </button>
      </div>
    </div>
  );
}
