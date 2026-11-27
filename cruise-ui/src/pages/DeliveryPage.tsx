import { useState, useEffect } from "react";
import { CreateTaskModal } from "@/features/delivery/CreateTaskModal";
import { useParams, useNavigate, useSearchParams, Link } from "react-router-dom";
import { projectPath, taskPath, useProjectKey } from "@/shared/routes";
import {
  useDeliveryTaskPage,
  useDeliveryFilterOptions,
  useDeliveryTaskByKey,
  useCreateDeliveryTask,
  useDeleteDeliveryTask,
  useSyncSources,
  useDeliveryConfig,
  useDeliveryRefusal,
  useJiraUrl,
} from "@/features/delivery/hooks";
import { phaseLabels } from "@/features/delivery/phaseLabels";
import { withoutQaChapters } from "@/features/delivery/guideChapters";
import { useQaAvailable } from "@/features/organization/hooks";
import type { PhaseStatus } from "@/features/delivery/api";
import { PipelineFilters } from "@/features/delivery/PipelineFilters";
import {
  EMPTY_PIPELINE_FILTERS,
  filtersFromSearchParams,
  filtersToSearchParams,
  hasActiveFilters,
  sortFromSearchParams,
  sortToSearchParams,
  toServerQuery,
} from "@/features/delivery/pipelineFilter";
import type { DeliverySort, DeliverySortKey, PipelineFilterState, PipelineFilterOptions } from "@/features/delivery/pipelineFilter";
import { cn } from "@/shared/ui/utils";
import { Refusal } from "@/shared/ui/Refusal";
import { HowToUseModal } from "@/shared/ui/HowToUseModal";
// The guide is a real markdown file in the repo, inlined at build time — the popup renders it as-is.
import deliveryGuide from "@/features/delivery/delivery-guide.md?raw";
import { GuideImage } from "@/features/delivery/GuideImage";
import { useGuideParts } from "@/features/guide/hooks";
import { withCliInstall } from "@/features/guide/guideText";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useDocumentTitle } from "@/shared/hooks/useDocumentTitle";
import { CircleHelp, RefreshCw, Plus } from "lucide-react";
import { ClaudePauseBanner } from "@/features/delivery/ClaudePauseBanner";
import { DeleteTaskModal } from "@/features/delivery/DeleteTaskModal";
import { TaskPage } from "@/features/delivery/task/TaskPage";
import { Pager, TaskList } from "@/features/delivery/list/TaskList";
import { ActiveFilterChips, FiltersButton, MineToggle, SearchBox } from "@/features/delivery/list/FilterPanel";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { isQaPhase, PHASES, statusLabels } from "@/features/delivery/task/model";

export function DeliveryPage() {
  const syncMutation = useSyncSources();
  const createMutation = useCreateDeliveryTask();
  const deleteMutation = useDeleteDeliveryTask();

  const { issueKey } = useParams();
  const projectKey = useProjectKey();
  const orgSlug = useOrgSlug();
  const navigate = useNavigate();
  const [showCreate, setShowCreate] = useState(false);
  const [showGuide, setShowGuide] = useState(false);
  const { data: guideParts } = useGuideParts();
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(10);
  const jiraUrl = useJiraUrl();
  const qa = useQaAvailable();
  const { data: deliveryConfig } = useDeliveryConfig();
  // Somebody with no role in the project only looks: Add Task and Sync sources say why they are inert.
  const viewOnly = useDeliveryRefusal();
  // Sync sources is inert with no source to sync from too: the server says which settings would give it one.
  const syncRefusal = viewOnly ?? deliveryConfig?.syncRefusal ?? null;
  const [deleteTarget, setDeleteTarget] = useState<{ id: string; issueKey: string } | null>(null);
  // The row's ⋯, which the delete dialog hands the focus back to: the menu item that opened it is gone by then.
  const [deleteFrom, setDeleteFrom] = useState<HTMLElement | null>(null);
  const mode = useShellMode();
  const phone = mode === "phone";
  const [deleteResult, setDeleteResult] = useState<{ issueKey: string; cascade: boolean; actions: string[]; warnings: string[] } | null>(null);
  const [searchParams, setSearchParams] = useSearchParams();
  // Hooks must run before the early return for a selected task — the "Only mine" filter needs the user.
  const user = useAuth((s) => s.user);


  const { data: selectedTask, isLoading: selectedLoading, error: selectedError } = useDeliveryTaskByKey(issueKey ?? null);

  const filters = filtersFromSearchParams(searchParams);
  const sort = sortFromSearchParams(searchParams);
  const setFilters = (next: PipelineFilterState) => {
    setPage(1); // a narrower list must not leave you stranded on a page that no longer exists
    const params = filtersToSearchParams(next);
    sortToSearchParams(sort, params); // changing a filter must not silently reset the chosen order
    setSearchParams(params, { replace: true });
  };
  const setSort = (key: DeliverySortKey) => {
    setPage(1); // a new order reshuffles the whole set — page 3 of the old order means nothing
    const next: DeliverySort =
      sort.key === key
        ? { key, dir: sort.dir === "asc" ? "desc" : "asc" }
        : { key, dir: key === "created" ? "desc" : "asc" }; // dates read newest-first, the rest A→Z
    const params = filtersToSearchParams(filters);
    sortToSearchParams(next, params);
    setSearchParams(params, { replace: true });
  };

  // Jira reports the assignee as a display name, so the server needs ours to resolve "only mine".
  const myDisplayName = [user?.firstName, user?.lastName].filter(Boolean).join(" ").trim();
  const pageParams = toServerQuery(filters, page, pageSize, myDisplayName || null, sort);
  // Filtering, search, "mine" and paging all run on the server; the detail view doesn't need the list.
  const { data: pageData, isLoading } = useDeliveryTaskPage(pageParams, !issueKey);
  const pageTasks = pageData?.items ?? [];
  const totalPages = Math.max(1, pageData?.totalPages ?? 1);
  const currentPage = Math.min(page, totalPages);
  const totalElements = pageData?.totalElements ?? 0;
  // Deleting the last row of the last page leaves you past the end, where the server has nothing to return.
  useEffect(() => {
    if (pageData && page > pageData.totalPages && pageData.totalPages > 0) setPage(pageData.totalPages);
  }, [pageData, page]);

  const { data: options } = useDeliveryFilterOptions();
  const filterOptions: PipelineFilterOptions = {
    // An organization without QA has no QA phase on any task: its filters offer none.
    phase: PHASES.filter((p) => qa || !isQaPhase(p)).map((p) => ({ value: p, label: phaseLabels[p] })),
    group: (options?.groups ?? []).filter((g) => qa || g.group !== "QA").map((g) => ({ value: g.group, label: g.label })),
    pipelineStatus: (Object.keys(statusLabels) as PhaseStatus[]).map((s) => ({ value: s, label: statusLabels[s] })),
    jiraStatus: (options?.jiraStatuses ?? []).map((s) => ({ value: s, label: s })),
    issueType: (options?.issueTypes ?? []).map((t) => ({ value: t, label: t })),
    repo: (options?.repos ?? []).map((r) => ({ value: r, label: r })),
  };

  // Back to the list keeps the pipeline filters but not the task's ?tab.
  const listSearch = (() => {
    const p = new URLSearchParams(searchParams);
    p.delete("tab");
    return p.toString();
  })();

  useDocumentTitle(
    issueKey
      ? selectedTask
        ? `${selectedTask.issueKey}${selectedTask.summary ? ` · ${selectedTask.summary}` : ""}`
        : issueKey
      : undefined
  );

  if (issueKey) {
    if (selectedLoading) {
      return <p className="text-gray-500">Loading...</p>;
    }
    if (!selectedTask || selectedError) {
      return (
        <div className="py-12 text-center">
          <p className="text-gray-500 mb-3">
            Ticket <span className="font-mono font-medium">{issueKey}</span> not found.
          </p>
          <Link to={projectPath(orgSlug, projectKey, "delivery", listSearch)} className="text-blue-700 hover:underline text-sm">
            ← Back to list
          </Link>
        </div>
      );
    }
    return (
      <>
        <ClaudePauseBanner />
        <TaskPage key={selectedTask.id} id={selectedTask.id} onBack={() => navigate(projectPath(orgSlug, projectKey, "delivery", listSearch))} />
      </>
    );
  }

  return (
    <div>
      {phone ? (
        // A phone: the title and three 44 px buttons in one row — the guide and Sync as icons, Add as the main one.
        <div className="mb-4 flex items-center gap-2">
          <h2 className="min-w-0 flex-1 text-lg font-bold leading-6 text-gray-900">AI Delivery Pipeline</h2>
          <button
            type="button"
            onClick={() => setShowGuide(true)}
            aria-label="How to use"
            className="grid h-11 w-11 shrink-0 place-items-center rounded-lg border border-border-strong bg-surface text-fg-2 hover:bg-sunken"
          >
            <CircleHelp className="h-[18px] w-[18px]" aria-hidden="true" />
          </button>
          <Refusal reason={syncRefusal} side="bottom">
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => !syncRefusal && syncMutation.mutate()}
                disabled={syncMutation.isPending}
                aria-label="Sync sources"
                className={cn(
                  "grid h-11 w-11 shrink-0 place-items-center rounded-lg border border-border-strong bg-surface text-fg-2 disabled:opacity-50",
                  syncRefusal ? "cursor-not-allowed opacity-50" : "hover:bg-sunken",
                )}
              >
                <RefreshCw className={cn("h-[18px] w-[18px]", syncMutation.isPending && "animate-spin")} aria-hidden="true" />
              </button>
            )}
          </Refusal>
          <Refusal reason={viewOnly} side="bottom">
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => !viewOnly && setShowCreate(true)}
                className={cn(
                  "inline-flex h-11 shrink-0 items-center gap-1.5 rounded-lg bg-blue-600 px-3.5 text-sm font-semibold text-white",
                  viewOnly ? "cursor-not-allowed opacity-50" : "hover:bg-blue-700 dark:hover:bg-blue-500",
                )}
              >
                <Plus className="h-4 w-4" aria-hidden="true" /> Add
              </button>
            )}
          </Refusal>
        </div>
      ) : (
        <div className="mb-6 flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-baseline gap-3">
            <h2 className="text-2xl font-bold text-gray-900">AI Delivery Pipeline</h2>
            <button type="button" onClick={() => setShowGuide(true)} className="text-sm text-blue-700 hover:underline">
              How to use
            </button>
          </div>
          <div className="flex flex-wrap gap-2">
            <Refusal reason={viewOnly} side="bottom">
              {(refused) => (
                <button
                  type="button"
                  {...refused}
                  onClick={() => !viewOnly && syncMutation.mutate()}
                  disabled={syncMutation.isPending}
                  className={cn(
                    "inline-flex items-center gap-2 px-4 py-2 bg-zinc-600 text-white text-sm font-medium rounded-lg disabled:opacity-50 transition-colors",
                    viewOnly ? "cursor-not-allowed opacity-50" : "hover:bg-zinc-700",
                  )}
                >
                  <RefreshCw className={cn("w-4 h-4", syncMutation.isPending && "animate-spin")} />
                  Sync sources
                </button>
              )}
            </Refusal>
            <Refusal reason={viewOnly} side="bottom">
              {(refused) => (
                <button
                  type="button"
                  {...refused}
                  onClick={() => !viewOnly && setShowCreate(true)}
                  className={cn(
                    "inline-flex items-center gap-2 px-4 py-2 bg-blue-600 text-white text-sm font-medium rounded-lg transition-colors",
                    viewOnly ? "cursor-not-allowed opacity-50" : "hover:bg-blue-700 dark:hover:bg-blue-500",
                  )}
                >
                  <Plus className="w-4 h-4" /> Add Task
                </button>
              )}
            </Refusal>
          </div>
        </div>
      )}
      <ClaudePauseBanner />

      {syncMutation.data && (() => {
        const { jira, jiraError, github, githubError, nothingToSync } = syncMutation.data;
        const warnings = [...(jira?.warnings ?? []), ...(github?.warnings ?? [])];
        const amber = !!nothingToSync || !!jiraError || !!githubError || warnings.length > 0 || jira?.total === 0;
        return (
          <div
            className={cn(
              "mb-4 p-2.5 border rounded-lg text-sm space-y-1",
              amber ? "bg-amber-50 text-amber-800 border-amber-200" : "bg-green-50 text-green-800 border-green-200",
            )}
          >
            {nothingToSync && <p>{nothingToSync}</p>}
            {/* With no ready status named nothing was searched for: the warning below says so, and there is no result to show. */}
            {jira && jira.readyStatus && (
              <p>
                Synced <span className="font-mono">{jira.projectKey}</span> ·{" "}
                <span className="font-mono">"{jira.readyStatus}"</span>
                {jira.syncLabel && (
                  <>
                    {" "}· label <span className="font-mono">"{jira.syncLabel}"</span>
                  </>
                )}
                : {jira.created} new, {jira.skipped} existing
                {/* Named, not silent: an ignored issue would otherwise look like one the sync failed to pick up. */}
                {jira.excluded > 0 && (
                  <span title="Issues with [POLICY] in the title and Acceptance Bugs are not delivered as tasks of their own — acceptance bugs are handled from their parent task's Bugs tab.">
                    , {jira.excluded} ignored
                  </span>
                )}{" "}
                ({jira.total} in Jira)
                {jira.linked > 0 && <> · {jira.linked} linked</>}
                {/* A zero result is nearly always the project, status or label being wrong, not an empty board. */}
                {jira.total === 0 && (
                  <span className="block mt-0.5 text-xs">
                    Nothing matched. Check the Jira project key, ready status{jira.syncLabel ? " and sync label" : ""} in
                    Settings — the status must be spelled exactly as in that project's workflow
                    {jira.syncLabel ? ", and issues must carry the label" : ""}.
                  </span>
                )}
              </p>
            )}
            {jiraError && <p className="text-red-700">Jira: {jiraError}</p>}
            {github && (
              <p>
                GitHub: {github.created} created, {github.linked} linked, {github.skipped} already had ({github.total} open
                issues{github.label ? <> labelled <span className="font-mono">"{github.label}"</span></> : ""} in{" "}
                <span className="font-mono">{github.repos.join(", ")}</span>)
              </p>
            )}
            {githubError && <p className="text-red-700">GitHub: {githubError}</p>}
            {warnings.length > 0 && (
              <ul className="list-disc list-inside text-xs">
                {warnings.map((w, i) => (
                  <li key={i}>{w}</li>
                ))}
              </ul>
            )}
          </div>
        );
      })()}

      {mode === "desktop" ? (
        <PipelineFilters options={filterOptions} value={filters} onChange={setFilters} resultCount={totalElements} />
      ) : (
        // A tablet or a phone: the search, Only mine and one Filters button for the rest; what is on shows as chips.
        <div className="mb-4 flex flex-col gap-2.5">
          <div className="flex flex-wrap items-center gap-2">
            <SearchBox value={filters} onChange={setFilters} className={phone ? "basis-full" : "flex-[1_1_260px]"} />
            <MineToggle value={filters} onChange={setFilters} />
            <FiltersButton
              options={filterOptions}
              value={filters}
              onChange={setFilters}
              resultCount={totalElements}
              phone={phone}
              pageSize={pageSize}
              onPageSize={(size) => {
                setPageSize(size);
                setPage(1);
              }}
            />
            <span className="ml-auto whitespace-nowrap text-[13px] text-muted">{hasActiveFilters(filters) ? `${totalElements} matching` : `${totalElements} tasks`}</span>
          </div>
          <ActiveFilterChips options={filterOptions} value={filters} onChange={setFilters} />
        </div>
      )}

      {isLoading ? (
        <p className="text-gray-500">Loading...</p>
      ) : pageTasks.length === 0 ? (
        <p className="text-gray-500 py-8 text-center">
          {hasActiveFilters(filters) ? (
            <>
              No tasks match the current filters.{" "}
              {filters.mineOnly && (
                <>
                  {/* A default-on filter has to offer its own way out. */}
                  <button
                    onClick={() => setFilters({ ...filters, mineOnly: false })}
                    className="text-blue-700 hover:underline"
                  >
                    Include tasks not assigned to me
                  </button>{" "}
                  or{" "}
                </>
              )}
              <button onClick={() => setFilters(EMPTY_PIPELINE_FILTERS)} className="text-blue-700 hover:underline">
                clear filters
              </button>
            </>
          ) : (
            "No delivery tasks. Sync from Jira or add manually."
          )}
        </p>
      ) : (
        <TaskList
          tasks={pageTasks}
          href={(task) => taskPath(orgSlug, projectKey, task.issueKey, searchParams.toString())}
          jiraHref={jiraUrl}
          sort={sort}
          onSort={setSort}
          onDelete={(task, from) => {
            setDeleteFrom(from);
            setDeleteTarget({ id: task.id, issueKey: task.issueKey });
          }}
        />
      )}

      {totalElements > 0 && (
        <Pager
          page={currentPage}
          totalPages={totalPages}
          pageSize={pageSize}
          total={totalElements}
          phone={phone}
          onPage={setPage}
          onPageSize={(size) => {
            setPageSize(size);
            setPage(1);
          }}
        />
      )}

      {showCreate && !viewOnly && (
        <CreateTaskModal
          onClose={() => setShowCreate(false)}
          onCreateFromJira={(key) => {
            createMutation.mutate(key);
            setShowCreate(false);
          }}
          onCreated={(task) => {
            setShowCreate(false);
            navigate(taskPath(orgSlug, projectKey, task.issueKey));
          }}
          isPending={createMutation.isPending}
          jiraProjectKey={deliveryConfig?.jiraProjectKey}
          newTasksInJira={deliveryConfig?.newTasksInJira}
        />
      )}

      {showGuide && (
        <HowToUseModal
          title="AI Delivery Pipeline — how it works"
          content={withCliInstall(qa ? deliveryGuide : withoutQaChapters(deliveryGuide), guideParts?.cliInstall)}
          renderImage={(src, alt) => <GuideImage src={src} alt={alt} />}
          onClose={() => setShowGuide(false)}
        />
      )}

      {deleteTarget && (
        <DeleteTaskModal
          issueKey={deleteTarget.issueKey}
          isPending={deleteMutation.isPending}
          returnFocus={deleteFrom}
          onClose={() => setDeleteTarget(null)}
          onConfirm={(cascade) => {
            deleteMutation.mutate(
              { id: deleteTarget.id, cascade },
              {
                onSuccess: (res) => {
                  setDeleteResult(res);
                  setDeleteTarget(null);
                },
              }
            );
          }}
        />
      )}

      {deleteResult && (
        <div className={`fixed bottom-4 right-4 max-w-md p-3 rounded-lg shadow-lg text-sm ${deleteResult.warnings.length === 0 ? "bg-green-50 text-green-900 border border-green-200" : "bg-amber-50 text-amber-900 border border-amber-200"}`}>
          <div className="flex items-start justify-between gap-3">
            <div className="min-w-0">
              <p className="font-medium">
                {deleteResult.issueKey} deleted ({deleteResult.cascade ? "cascade" : "soft"})
              </p>
              <ul className="mt-1 text-xs opacity-90 list-disc list-inside">
                {deleteResult.actions.map((a, i) => <li key={`a${i}`}>{a}</li>)}
                {deleteResult.warnings.map((w, i) => <li key={`w${i}`} className="text-red-700">⚠ {w}</li>)}
              </ul>
            </div>
            <button onClick={() => setDeleteResult(null)} className="text-xs underline shrink-0">dismiss</button>
          </div>
        </div>
      )}
    </div>
  );
}
