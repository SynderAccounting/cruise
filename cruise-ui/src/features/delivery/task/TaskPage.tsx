import { Suspense, useRef, useState, type ReactNode } from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import type { DeliveryPhase, DeliveryTask, PullRequestMergeResult, RepoTargetInfo } from "../api";
import {
  useAdvancePhase,
  useAgentsForAssignment,
  useAssignablePhases,
  useAvailableRepos,
  useCloseTask,
  useContinuePhase,
  useDeleteDeliveryTask,
  useDeliveryConfig,
  useDeliveryRefusal,
  useDeliveryTask,
  useDuplicateOf,
  useEngines,
  useFullRework,
  useJiraUrl,
  useMergeConflicts,
  useMergePullRequests,
  usePhaseDocuments,
  usePhaseGroups,
  useQaRework,
  useRefreshPrStatus,
  useRequestChanges,
  useSetAutopilot,
  useSetRepoTargets,
  useSetTaskOwner,
  useStartPhase,
  useStartQa,
  useStopPhase,
  useTaskBugs,
  useUpdatePhaseExecutors,
  useUpdatePhases,
} from "../hooks";
import { CruiseTaskText } from "../CruiseTaskText";
import { TaskLinks } from "../TaskLinks";
import { MergeConflictsModal } from "../MergeConflictsModal";
import { HandoverByHandModal } from "../HandoverByHandModal";
import { DeleteTaskModal } from "../DeleteTaskModal";
import { Chat } from "@/features/chat/Chat";
import { FORMER_CHAT_ADDRESS } from "@/app/LegacyRedirect";
import { useLocalSessions, useQaAvailable } from "@/features/organization/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { useToast } from "@/shared/hooks/useToast";
import { useWebSocket, useWebSocketSubscribe } from "@/shared/hooks/useWebSocket";
import { taskPath, useProjectKey } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import { isQaPhase, nextPhase, phaseStarted } from "./model";
import { computeActions, computeAttention, computeNow, deriveFacts, type AttentionAction, type TaskContext } from "./state";
import { NowCard } from "./NowCard";
import { PhoneActionBar, TaskHeader, type ActionHandler } from "./TaskHeader";
import { ProgressCard } from "./ProgressCard";
import { HandoverKeptCard } from "./HandoverKeptCard";
import { NeedsHumanBanner } from "./NeedsHumanBanner";
import { PullRequestsCard } from "./PullRequestsCard";
import { DetailsCard } from "./SideCards";
import { QaEnvCard } from "./QaEnvCard";
import { RunSettingsCard } from "./run/RunSettingsCard";
import { openSkillPhases } from "./run/taskSkills";
import { BugsPanel, DocumentsPanel, FeedbackHistory, InsightsList, LiveMark, LogPanel, TabBar, TASK_TABS, type TaskTab } from "./TaskTabs";
import { appendLiveLog } from "./taskLog";
import { CloseAsDoneDialog, DuplicateOfDialog, MergePullRequestsDialog, RepoPickerDialog, RequestChangesDialog, StartQaDialog } from "./dialogs";
import { lazyPage } from "@/app/lazyPage";

// The Sources tab renders markdown: loaded with that chunk, when the tab is first opened.
const SourcesTab = lazyPage(() => import("../SourcesTab").then((m) => m.SourcesTab));
const TaskSettingsTab = lazyPage(() => import("./settings/TaskSettingsTab").then((m) => m.TaskSettingsTab));

type Dialog = "requestChanges" | "startQa" | "delete" | "duplicate" | "byHand" | "repos-start" | "repos-edit" | "closeAsDone" | null;

/**
 * The task page: the header with the state's buttons; on the left the
 * Now card — what is going on, what needs attention, whom the task waits on — the pull requests and the tabs, the one
 * needed now open; on the right Progress, Details and Run settings. One column below 1100 px with the phases as a line;
 * on a phone the buttons move to a bar at the bottom and dialogs rise as sheets.
 */
export function TaskPage({ id, onBack }: { id: string; onBack: () => void }) {
  const mode = useShellMode();
  const phone = mode === "phone";
  const { data: t } = useDeliveryTask(id);
  const { data: docs = [], isLoading: docsLoading, error: docsError, refetch: refetchDocs } = usePhaseDocuments(id, t?.phaseStatus === "RUNNING");
  // Only when there is nothing to show: a failed background poll must not hide the documents we already have.
  const docsFailed = !!docsError && docs.length === 0;
  // Without QA there are no acceptance bugs to read: no tab, no Jira call, no polling.
  const qa = useQaAvailable();
  const { reason: localSessionsReason } = useLocalSessions();
  const { data: bugs = [] } = useTaskBugs(qa ? id : null);
  const me = useAuth((s) => s.user);
  const isManager = useAuth((s) => s.hasRole("MANAGER") || s.hasRole("PROJECT_MANAGER"));
  const isLead = useAuth((s) => s.hasRole("LEAD"));
  // A manager, the project's Project Manager or its Lead may choose who runs any task's phases, everyone else with a role in
  // the project only their own task's — the endpoint enforces the same. Somebody with no role only looks.
  const viewOnly = useDeliveryRefusal();
  const ownsTask = !!me?.email && (t?.operatorEmail ?? t?.assigneeEmail ?? "").toLowerCase() === me.email.toLowerCase();
  const canAssignExecutors = !viewOnly && (isManager || isLead || ownsTask);
  const { data: assignablePhases = [] } = useAssignablePhases(canAssignExecutors);
  const { data: phaseGroups = [] } = usePhaseGroups();
  const { data: agents = [] } = useAgentsForAssignment(canAssignExecutors);
  const { data: engines = [] } = useEngines();
  const { data: deliveryConfig } = useDeliveryConfig();
  const { data: availableRepos = [] } = useAvailableRepos();
  const jiraUrl = useJiraUrl();
  const navigate = useNavigate();
  const projectKey = useProjectKey();
  const orgSlug = useOrgSlug();
  const addToast = useToast((s) => s.add);

  const startPhase = useStartPhase();
  const continuePhase = useContinuePhase();
  const stopPhase = useStopPhase();
  const advance = useAdvancePhase();
  const requestChanges = useRequestChanges();
  const fullRework = useFullRework();
  const qaRework = useQaRework();
  const startQa = useStartQa();
  const updatePhases = useUpdatePhases();
  const setAutopilot = useSetAutopilot();
  const setOwner = useSetTaskOwner();
  const setRepos = useSetRepoTargets();
  const refreshPrs = useRefreshPrStatus();
  const mergeConflicts = useMergeConflicts();
  const mergePrs = useMergePullRequests();
  const closeTask = useCloseTask();
  const setExecutors = useUpdatePhaseExecutors();
  const deleteTask = useDeleteDeliveryTask();
  const duplicateOf = useDuplicateOf();
  const isPending =
    startPhase.isPending || continuePhase.isPending || stopPhase.isPending || advance.isPending || updatePhases.isPending || setAutopilot.isPending || requestChanges.isPending;

  // Live log chunks: shown after what the Log tab read as the session streams; its next read takes them in.
  const queryClient = useQueryClient();
  const { connected: wsConnected } = useWebSocket();
  const projectId = useAuth((s) => s.currentProjectId);
  useWebSocketSubscribe(projectId ? `/topic/project/${projectId}/delivery/${id}/log` : null, (body) => {
    appendLiveLog(queryClient, id, typeof body === "string" ? body : String(body));
  });

  // The tab lives in the address (?tab=chat) so it can be linked to; `?tab=` with its name still opens
  // it. With none chosen, the tab needed now is open: Sources before a start, Phase output while it runs, Documents while
  // it waits for approval, Bugs once QA found some.
  const [params, setParams] = useSearchParams();
  const tabParam = params.get("tab") === FORMER_CHAT_ADDRESS.taskTab ? "chat" : params.get("tab");
  const [docPhase, setDocPhase] = useState<string | null>(null);
  const [dialog, setDialog] = useState<Dialog>(null);
  const [returnTo, setReturnTo] = useState<HTMLElement | null>(null);
  const [mergeTarget, setMergeTarget] = useState<RepoTargetInfo | null>(null);
  const [duplicateError, setDuplicateError] = useState<string | null>(null);
  // Merge from Cruise: the pull request asked about (null repo: Merge all), and what the last merge answered.
  const [mergeAsk, setMergeAsk] = useState<{ repo: string | null } | null>(null);
  const [mergeResults, setMergeResults] = useState<PullRequestMergeResult[] | null>(null);
  const [closeError, setCloseError] = useState<string | null>(null);
  const [runOpenChoice, setRunOpenChoice] = useState<boolean | null>(null);
  const runRef = useRef<HTMLDetailsElement>(null);

  if (!t) return <p className="text-muted">Loading...</p>;

  const ctx: TaskContext = {
    qa,
    me: me?.email ?? null,
    approvalThreshold: deliveryConfig?.approvalThreshold ?? 2,
    baseBranch: deliveryConfig?.baseBranch ?? null,
    executorDefaults: deliveryConfig?.executorDefaults ?? {},
    docs,
    localSessionsReason,
    canAssignExecutors,
  };
  const f = deriveFacts(t, ctx);
  const now = computeNow(t, f, ctx);
  const attention = computeAttention(t, f, ctx, jiraUrl);
  const actions = computeActions(t, f, ctx);

  const autoTab: TaskTab =
    f.isRunning
      ? "log"
      : qa && isQaPhase(t.phase) && (bugs.length > 0 || t.qaAgentResolution === "FAILED")
        ? "bugs"
        : (f.canAdvance || f.isDone) && docs.length > 0
          ? "docs"
          : !f.anythingStarted
            ? "sources"
            : t.phaseStatus === "FAILED"
              ? "log"
              : docs.length > 0
                ? "docs"
                : "log";
  const tab: TaskTab = TASK_TABS.includes(tabParam as TaskTab) && (qa || tabParam !== "bugs") ? (tabParam as TaskTab) : autoTab;
  const selectTab = (next: TaskTab) => {
    const p = new URLSearchParams(params);
    p.set("tab", next);
    if (next !== "settings") p.delete("view");
    setParams(p, { replace: true });
  };
  const openDoc = (phase: string) => {
    setDocPhase(phase);
    selectTab("docs");
  };

  // The phases' skills and the executors of phases that have not started: Run settings is open while either can still change.
  const runChangeable =
    !f.isDone && (openSkillPhases(t).length > 0 || (canAssignExecutors && assignablePhases.some((p) => !phaseStarted(t, p as DeliveryPhase))));
  const runOpen = runOpenChoice ?? (mode === "desktop" && runChangeable);
  const openExecutor = () => {
    setRunOpenChoice(true);
    // After the card has opened: scroll to it and focus the next phase's executor.
    requestAnimationFrame(() =>
      setTimeout(() => {
        runRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
        document.getElementById(`executor-${f.next}`)?.focus();
      }, 0),
    );
  };

  const togglePhase = (p: DeliveryPhase) => {
    const enabled = t.phases.includes(p);
    const next = enabled ? t.phases.filter((x) => x !== p) : [...t.phases, p];
    if (next.length === 0) return; // keep at least one phase enabled
    updatePhases.mutate({ id, phases: next });
  };

  // On QA, Retry re-runs the QA rework via its own endpoint, keeping the operator's latest QA Change Request — or the
  // latest Jira comments when there is none — and the repositories they scoped.
  const qaFeedback = t.feedbackHistory.filter((fb) => isQaPhase(fb.phase));
  const lastQaReworkComment = qaFeedback.length ? qaFeedback.reduce((a, b) => ((b.createdAt ?? "") >= (a.createdAt ?? "") ? b : a)).comment : undefined;

  const open = (next: Dialog, from: HTMLElement | null) => {
    setReturnTo(from);
    setDialog(next);
  };
  const onAction: ActionHandler = (action, from) => {
    switch (action) {
      case "start":
        return startPhase.mutate(id);
      case "setRepos":
        return open("repos-start", from);
      case "startQa":
        return open("startQa", from);
      case "stop":
        return stopPhase.mutate(id);
      case "retry":
        return isQaPhase(t.phase) ? qaRework.mutate({ id, comment: lastQaReworkComment, repos: t.reworkRepos ?? undefined }) : continuePhase.mutate(id);
      case "startOver":
        return startPhase.mutate(id);
      case "approveRun":
      case "approveAnywayRun":
        return advance.mutate({ id, autoStart: true });
      case "approveOnly":
      case "approveAnywayOnly":
      case "approveReview":
      case "retryHandover":
      case "approveClose":
        return advance.mutate({ id, autoStart: false });
      case "fillByHand":
        return open("byHand", from);
      case "requestChanges":
        return open("requestChanges", from);
      case "duplicateOf":
        setDuplicateError(null);
        return open("duplicate", from);
      case "closeAsDone":
        setCloseError(null);
        return open("closeAsDone", from);
      case "delete":
        return open("delete", from);
      case "approveAnyway":
        return;
    }
  };
  const onAttention = (action: Extract<AttentionAction, { kind: "button" }>) => {
    switch (action.id) {
      case "runAsMe":
        if (me?.email) setOwner.mutate({ id, email: me.email });
        return;
      case "setRepos":
        return open("repos-edit", document.activeElement as HTMLElement | null);
      case "startQa":
        return open("startQa", document.activeElement as HTMLElement | null);
      case "openGuardrail":
        return openDoc("PLAN");
      case "resolveConflicts": {
        setReturnTo(document.activeElement as HTMLElement | null);
        setMergeTarget(t.repoTargets.find((rt) => rt.repo === action.repo) ?? null);
        return;
      }
    }
  };
  const close = () => setDialog(null);

  const tabs: { key: TaskTab; label: string; badge?: ReactNode }[] = [
    {
      key: "docs",
      label: "Documents",
      badge: docs.length > 0 ? <span className="rounded-full bg-gray-100 px-1.5 text-xs font-medium text-gray-600">{docs.length}</span> : undefined,
    },
    { key: "log", label: "Phase output", badge: f.isRunning && wsConnected ? <LiveMark /> : undefined },
    { key: "sources", label: "Sources" },
    { key: "settings", label: "Settings" },
    ...(qa
      ? [{ key: "bugs" as const, label: "Bugs", badge: bugs.length > 0 ? <span className="rounded-full bg-red-100 px-1.5 text-xs font-medium text-red-700">{bugs.length}</span> : undefined }]
      : []),
    { key: "chat", label: "Chat" },
    ...(t.feedbackHistory.length > 0
      ? [{ key: "feedback" as const, label: "Change requests", badge: <span className="rounded-full bg-amber-100 px-1.5 text-xs font-medium text-amber-700">{t.feedbackHistory.length}</span> }]
      : []),
    ...(t.insights.length > 0
      ? [{ key: "insights" as const, label: "Insights", badge: <span className="rounded-full bg-purple-100 px-1.5 text-xs font-medium text-purple-700">{t.insights.length}</span> }]
      : []),
  ];
  const tabSection = (
    <div className="flex flex-col gap-3">
      <TabBar tabs={tabs} active={tab} onSelect={selectTab} />
      <div role="tabpanel">
        {tab === "docs" && (
          <DocumentsPanel task={t} qa={qa} docs={docs} loading={docsLoading} failed={docsFailed} error={docsError} refetch={() => void refetchDocs()} phase={docPhase} onPhase={setDocPhase} />
        )}
        {tab === "log" && <LogPanel task={t} preparing={f.preparing} canStart={f.canStart} />}
        {tab === "sources" && (
          <Suspense fallback={<p className="p-6 text-sm text-muted">Loading…</p>}>
            <SourcesTab taskId={id} refusal={t.actionRefusal ?? null} />
          </Suspense>
        )}
        {tab === "settings" && (
          <Suspense fallback={<p className="p-6 text-sm text-muted">Loading…</p>}>
            <TaskSettingsTab taskId={id} />
          </Suspense>
        )}
        {qa && tab === "bugs" && <BugsPanel task={t} approvalThreshold={ctx.approvalThreshold} jiraHref={jiraUrl} />}
        {tab === "chat" && <Chat taskId={id} />}
        {tab === "feedback" && <FeedbackHistory items={t.feedbackHistory} />}
        {tab === "insights" && <InsightsList items={t.insights} />}
      </div>
    </div>
  );

  const hint = { phase: t.phase, next: t.phase === "DONE" ? null : nextPhase(t), qa };
  const nowCard = <NowCard now={now} attention={attention} phone={phone} hint={hint} onAttention={onAttention} onChangeExecutor={openExecutor} />;
  const cruiseText = t.tracker === "NONE" && <CruiseTaskText task={t} />;
  const prCard = (
    <PullRequestsCard
      task={t}
      approvalThreshold={ctx.approvalThreshold}
      refreshing={refreshPrs.isPending}
      onRefresh={() => refreshPrs.mutate(t.id)}
      onEditRepos={() => open("repos-edit", document.activeElement as HTMLElement | null)}
      onSetRepos={() => open(t.phaseStatus === "PENDING" ? "repos-start" : "repos-edit", document.activeElement as HTMLElement | null)}
      merge={{
        pending: mergePrs.isPending,
        onMerge: (repo) => {
          setReturnTo(document.activeElement as HTMLElement | null);
          setMergeAsk({ repo });
        },
        results: mergeResults,
        onDismissResults: () => setMergeResults(null),
      }}
    />
  );
  const progress = (variant: "rail" | "line" | "phone") => (
    <ProgressCard
      task={t}
      groups={phaseGroups}
      qa={qa}
      facts={f}
      tone={now.tone}
      engines={engines}
      docPhases={new Set(docs.map((d) => d.phase))}
      variant={variant}
      isPending={isPending}
      onToggle={togglePhase}
      onOpenDoc={openDoc}
    />
  );
  const details = (
    <DetailsCard
      task={t}
      facts={f}
      jiraHref={jiraUrl(t.issueKey)}
      me={me?.email ?? null}
      twoColumns={mode !== "desktop"}
      isPending={isPending}
      ownerPending={setOwner.isPending}
      onSetOwner={(email) => setOwner.mutate({ id: t.id, email })}
      onToggleAutopilot={(enabled) => setAutopilot.mutate({ id, enabled })}
    />
  );
  const qaEnv = qa && isQaPhase(t.phase) && <QaEnvCard taskId={id} />;
  const kept = <HandoverKeptCard task={t} />;
  const links = <TaskLinks task={t} />;
  // A done task has nothing left to set: its Run settings go, as Edit phases does.
  const runSettings = !f.isDone && (
    <RunSettingsCard
      ref={runRef}
      task={t}
      open={runOpen}
      onOpenChange={(value) => value !== runOpen && setRunOpenChoice(value)}
      canAssignExecutors={canAssignExecutors}
      assignablePhases={assignablePhases}
      agents={agents}
      engines={engines}
      executorDefaults={ctx.executorDefaults}
      executorsPending={setExecutors.isPending}
      onSetExecutors={(executors) => setExecutors.mutate({ id, executors })}
    />
  );

  return (
    <div className={cn("mx-auto flex w-full max-w-[1120px] flex-col", phone ? "gap-3.5 pb-28" : "gap-5")}>
      <TaskHeader task={t} now={now} jiraHref={jiraUrl(t.issueKey)} actions={actions} onAction={onAction} onBack={onBack} mode={mode} running={f.isRunning && !f.preparing} />
      <NeedsHumanBanner task={t} />
      {mode === "desktop" ? (
        <div className="flex items-start gap-5">
          <div className="flex min-w-0 flex-1 flex-col gap-4">
            {nowCard}
            {cruiseText}
            {prCard}
            {kept}
            {tabSection}
          </div>
          <aside aria-label="Task context" className="flex w-[320px] shrink-0 flex-col gap-4">
            {progress("rail")}
            {details}
            {qaEnv}
            {links}
            {runSettings}
          </aside>
        </div>
      ) : (
        <div className={cn("flex flex-col", phone ? "gap-3.5" : "gap-4")}>
          {nowCard}
          {cruiseText}
          {progress(phone ? "phone" : "line")}
          {prCard}
          {kept}
          {tabSection}
          {details}
          {qaEnv}
          {links}
          {runSettings}
        </div>
      )}
      {phone && <PhoneActionBar actions={actions} onAction={onAction} />}

      {dialog === "requestChanges" && (
        <RequestChangesDialog
          title={`${t.phase} phase`}
          context="task"
          phases={t.phases}
          currentPhase={t.phase}
          reviewDisabled={f.reviewChangesDisabled}
          qaMode={isQaPhase(t.phase)}
          repoTargets={t.repoTargets}
          returnFocus={returnTo}
          onClose={close}
          onSubmitReview={(comment, repos) => {
            if (isQaPhase(t.phase)) qaRework.mutate({ id, comment: comment || undefined, repos });
            else requestChanges.mutate({ id, comment, repos });
            close();
          }}
          onSubmitFullRework={(comment, fromPhase, repos) => {
            if (fromPhase) fullRework.mutate({ id, fromPhase, comment, repos });
            close();
          }}
          isPending={isPending || fullRework.isPending || qaRework.isPending}
        />
      )}
      {dialog === "startQa" && (
        <StartQaDialog
          taskId={id}
          issueKey={t.issueKey}
          inJira={t.tracker === "JIRA"}
          returnFocus={returnTo}
          onClose={close}
          onSubmit={(qaMode, testServerNumber) => startQa.mutate({ id, mode: qaMode, testServerNumber }, { onSuccess: close })}
          isPending={startQa.isPending}
        />
      )}
      {dialog === "byHand" && <HandoverByHandModal taskId={id} issueKey={t.issueKey} onClose={close} returnFocus={returnTo} />}
      {mergeTarget && (
        <MergeConflictsModal
          target={mergeTarget}
          baseBranch={ctx.baseBranch ?? "the base branch"}
          returnFocus={returnTo}
          onClose={() => setMergeTarget(null)}
          onConfirm={() => mergeConflicts.mutate({ id, repo: mergeTarget.repo }, { onSettled: () => setMergeTarget(null) })}
          isPending={mergeConflicts.isPending}
        />
      )}
      {mergeAsk && (
        <MergePullRequestsDialog
          task={t}
          repo={mergeAsk.repo}
          baseBranch={ctx.baseBranch}
          isPending={mergePrs.isPending}
          returnFocus={returnTo}
          onClose={() => setMergeAsk(null)}
          onConfirm={() =>
            mergePrs.mutate(
              { id, repo: mergeAsk.repo ?? undefined },
              {
                onSuccess: (res) => {
                  queryClient.setQueryData<DeliveryTask>(["delivery", id], res.task);
                  setMergeResults(res.results);
                },
                onSettled: () => setMergeAsk(null),
              },
            )
          }
        />
      )}
      {dialog === "closeAsDone" && (
        <CloseAsDoneDialog
          task={t}
          phaseLabel={now.label}
          isPending={closeTask.isPending}
          error={closeError}
          returnFocus={returnTo}
          onClose={close}
          onSubmit={(body) => {
            setCloseError(null);
            closeTask.mutate(
              { id, body },
              {
                onSuccess: (res) => {
                  queryClient.setQueryData<DeliveryTask>(["delivery", id], res.task);
                  addToast({ title: `${t.issueKey} closed as done`, message: res.done.join("\n"), type: "success" });
                  if (res.warnings.length > 0) addToast({ title: "Closed — with something left to look at", message: res.warnings.join("\n"), type: "warning" });
                  close();
                },
                onError: (err) => setCloseError(apiErrorMessage(err, "Could not close the task.")),
              },
            );
          }}
        />
      )}
      {dialog === "delete" && (
        <DeleteTaskModal
          issueKey={t.issueKey}
          isPending={deleteTask.isPending}
          returnFocus={returnTo}
          onClose={close}
          onConfirm={(cascade) =>
            deleteTask.mutate(
              { id, cascade },
              {
                onSuccess: (res) => {
                  addToast({ title: `${res.issueKey} deleted (${res.cascade ? "cascade" : "soft"})`, message: res.actions.join("\n"), type: "success" });
                  if (res.warnings.length > 0) addToast({ title: "Delete finished with warnings", message: res.warnings.join("\n"), type: "warning" });
                  close();
                  onBack();
                },
              },
            )
          }
        />
      )}
      {dialog === "duplicate" && (
        <DuplicateOfDialog
          pending={duplicateOf.isPending}
          error={duplicateError}
          returnFocus={returnTo}
          onClose={close}
          onSubmit={async (key) => {
            setDuplicateError(null);
            try {
              const other = await duplicateOf.mutateAsync({ id, key });
              close();
              navigate(taskPath(orgSlug, projectKey, other.issueKey));
            } catch (err) {
              setDuplicateError(apiErrorMessage(err, "Could not fold this task into that one."));
            }
          }}
        />
      )}
      {(dialog === "repos-start" || dialog === "repos-edit") && (
        <RepoPickerDialog
          mode={dialog === "repos-start" ? "start" : "edit"}
          availableRepos={availableRepos}
          targets={t.repoTargets}
          isPending={setRepos.isPending}
          returnFocus={returnTo}
          onClose={close}
          onConfirm={(repos) =>
            setRepos.mutate(
              { id, repos },
              {
                onSuccess: () => {
                  const startAfterwards = dialog === "repos-start";
                  close();
                  if (startAfterwards) startPhase.mutate(id);
                },
              },
            )
          }
        />
      )}
    </div>
  );
}
