import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  type CloseTaskRequest,
  type CreateCruiseTaskRequest,
  deliveryApi,
  type DeliveryPhase,
  type HandoverKeptView,
  type JiraHandoverByHand,
  type PhaseDocumentEdit,
  type PhaseSkillsChange,
} from "./api";
import { SKILLS_KEY } from "@/features/skills/hooks";
import { useToast } from "@/shared/hooks/useToast";
import { useDebouncedValue } from "@/shared/hooks/useDebouncedValue";
import { apiErrorMessage } from "@/shared/api/errorMessage";

const LIST_KEY = ["delivery"];

/**
 * One page of the pipeline list. The filters travel to the server, so the page is sliced from the filtered
 * set — paginating a client-side-filtered list would show the wrong rows.
 */
export function useDeliveryTaskPage(params: URLSearchParams, enabled = true) {
  return useQuery({
    queryKey: ["delivery", "page", params.toString()],
    queryFn: () => deliveryApi.listPage(params),
    refetchInterval: 30_000,
    // Keep the previous page on screen while the next one loads, so paging doesn't blank the table.
    placeholderData: (prev) => prev,
    enabled,
  });
}

/** Values for the filter dropdowns, across all tasks rather than the page on screen. */
export function useDeliveryFilterOptions() {
  return useQuery({
    queryKey: ["delivery", "filter-options"],
    queryFn: deliveryApi.filterOptions,
    staleTime: 60_000,
  });
}

/** The pipeline's stages — the grouping the phase strip frames. The organization's own: they change only when its QA does. */
export function usePhaseGroups() {
  return useQuery({
    queryKey: ["delivery", "phase-groups"],
    queryFn: deliveryApi.phaseGroups,
    staleTime: 5 * 60_000,
  });
}

/** The card is addressed by issue key in the URL. */
export function useDeliveryTaskByKey(issueKey: string | null) {
  return useQuery({
    queryKey: ["delivery", "by-key", issueKey],
    queryFn: () => deliveryApi.getByIssueKey(issueKey!),
    enabled: !!issueKey,
    retry: false,
  });
}

export function useDeliveryTask(id: string | null) {
  return useQuery({
    queryKey: ["delivery", id],
    queryFn: () => deliveryApi.getById(id!),
    enabled: !!id,
    refetchInterval: 10_000,
  });
}

/**
 * The logs the task's log replaced, newest first, without their text. Read again when the task's phase changes —
 * that is when one is archived — and every minute for the ones somebody else's action archived meanwhile.
 */
export function useArchivedLogs(id: string | null, phase: string | undefined) {
  return useQuery({
    queryKey: ["delivery", id, "logs", phase],
    queryFn: () => deliveryApi.getArchivedLogs(id!),
    enabled: !!id,
    refetchInterval: 60_000,
  });
}

/** One archived log, whole. It never changes, so it is read once. */
export function useArchivedLog(id: string | null, logId: string | null) {
  return useQuery({
    queryKey: ["delivery", id, "logs", "entry", logId],
    queryFn: () => deliveryApi.getArchivedLog(id!, logId!),
    enabled: !!id && !!logId,
    staleTime: Infinity,
  });
}

/**
 * Phase documents for the card's Documents tab. Reading them can involve GitHub, so the poll is only fast
 * while a phase is running — that is the one situation where a new document can appear on its own. Every
 * mutation invalidates the "delivery" prefix anyway, so an approve or a start refreshes this immediately.
 */
export function usePhaseDocuments(id: string | null, phaseRunning = false) {
  return useQuery({
    queryKey: ["delivery", id, "docs"],
    queryFn: () => deliveryApi.getDocs(id!),
    enabled: !!id,
    refetchInterval: phaseRunning ? 15_000 : 60_000,
  });
}

/** A task's snapshots for its Sources tab — polled every few seconds while one is being collected. */
export function useTaskSources(id: string | null) {
  return useQuery({
    queryKey: ["delivery", id, "sources"],
    queryFn: () => deliveryApi.getSources(id!),
    enabled: !!id,
    refetchInterval: (query) => {
      const status = query.state.data?.current?.snapshot.status;
      return status === "QUEUED" || status === "COLLECTING" ? 5_000 : 60_000;
    },
  });
}

/** An earlier snapshot of the task, when somebody picks one. */
export function useSnapshot(id: string | null, number: number | null) {
  return useQuery({
    queryKey: ["delivery", id, "sources", number],
    queryFn: () => deliveryApi.getSnapshot(id!, number!),
    enabled: !!id && number != null,
  });
}

export function useRefreshSources(id: string | null) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => deliveryApi.refreshSources(id!),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["delivery", id, "sources"] }),
  });
}

/** Deletes a snapshot of the task, with its items and files. */
export function useDeleteSnapshot(id: string | null) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (number: number) => deliveryApi.deleteSnapshot(id!, number),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["delivery", id, "sources"] }),
  });
}

/** Switches the task's phases on or off for reading its snapshot — what counts while Settings says per-task. */
export function useChooseSnapshotReading(id: string | null) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (on: boolean) => deliveryApi.chooseSnapshotReading(id!, on),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["delivery", id, "sources"] }),
  });
}

/** One more source for the task's newest finished snapshot — the tab shows it once the collector has loaded it. */
export function useRequestSource(id: string | null) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { kind: string; ref: string; reason: string }) => deliveryApi.requestSource(id!, body),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["delivery", id, "sources"] }),
  });
}

export function useCreateDeliveryTask() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (issueKey: string) => deliveryApi.create(issueKey),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
    // The form is closed by then: a key Jira does not know, an Epic, or an issue with its task already says so here.
    onError: (err) => addToast({ title: "Task not created", message: apiErrorMessage(err, "Could not create the task from Jira."), type: "error" }),
  });
}

/** A task made in Cruise. */
export function useCreateCruiseTask() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateCruiseTaskRequest) => deliveryApi.createInCruise(request),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
  });
}

/** The text of a task made in Cruise, edited on its card. */
export function useUpdateTaskDescription() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (vars: { id: string; description: string | null }) => deliveryApi.updateDescription(vars.id, vars.description),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
  });
}

export function useStartPhase() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (id: string) => deliveryApi.startPhase(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
    onError: (err) => addToast({ title: "Could not start the phase", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useContinuePhase() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (id: string) => deliveryApi.continuePhase(id),
    onSuccess: (_data, id) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", id] });
    },
    onError: (err) => addToast({ title: "Could not continue the phase", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useSetAutopilot() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      deliveryApi.setAutopilot(id, enabled),
    onSuccess: (_data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
    },
  });
}

/** Hand a task's GitHub identity to someone (or null → back to Jira's assignee). */
export function useSetTaskOwner() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, email }: { id: string; email: string | null }) =>
      deliveryApi.setOwner(id, email),
    onSuccess: (data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
      // The backend asks the new owner's token whether it can see the task's repositories. Say so NOW —
      // the alternative is finding out from a phase that ends hours later with no pull request.
      if (data.githubTokenError) addToast({ title: "GitHub refused the token", message: data.githubTokenError, type: "error" });
    },
  });
}

export function useAvailableRepos() {
  return useQuery({
    queryKey: ["delivery", "available-repos"],
    queryFn: deliveryApi.availableRepos,
    staleTime: 5 * 60_000,
  });
}

export function useSetRepoTargets() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, repos }: { id: string; repos: string[] }) =>
      deliveryApi.setRepoTargets(id, repos),
    onSuccess: (_data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      // Prefix-matching also refreshes ["delivery", id, "docs"] — docs are per repo target.
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
    },
    onError: (err) => addToast({ title: "Could not update the repositories", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useRefreshPrStatus() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (id: string) => deliveryApi.refreshPrStatus(id),
    onSuccess: (data, id) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", id] });
      // A refresh that read nothing must say so — otherwise an unchanged value reads as a verified one.
      if (data.problems.length > 0) addToast({ title: "Refresh could not read everything from GitHub", message: data.problems.join("\n"), type: "warning" });
    },
    onError: (err) => addToast({ title: "Could not refresh the pull requests", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useMergeConflicts() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, repo }: { id: string; repo: string }) => deliveryApi.mergeConflicts(id, repo),
    // A refusal refetches too: the server has read the pull request again by then, and PR Info may have changed.
    onSettled: (_data, _err, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
    },
    onSuccess: (data) => {
      addToast({
        title: data.started ? "Merge started" : "Nothing to merge",
        message: data.message,
        type: data.started ? "success" : "info",
      });
    },
    onError: (err) =>
      addToast({ title: "Merge conflicts refused", message: apiErrorMessage(err, "Could not start the merge."), type: "error" }),
  });
}

/**
 * Merge from Cruise: one repository's pull request ([repo]) or, without one, every ready one. A refusal refetches too: what
 * the card shows of the pull requests may have changed meanwhile.
 */
export function useMergePullRequests() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, repo }: { id: string; repo?: string }) => (repo ? deliveryApi.mergePullRequest(id, repo) : deliveryApi.mergeAllPullRequests(id)),
    onSettled: (_data, _err, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
    },
    onSuccess: (data) => {
      const merged = data.results.filter((r) => r.outcome === "MERGED").length;
      const others = data.results.length - merged;
      addToast({
        title: merged > 0 ? `Merged ${merged} pull request${merged === 1 ? "" : "s"}` : "Nothing was merged",
        message: others > 0 ? `${others} left as they are — the card says why.` : data.results.map((r) => r.pullRequest).join(", "),
        type: merged > 0 && others === 0 ? "success" : "warning",
      });
    },
    onError: (err) => addToast({ title: "Merge refused", message: apiErrorMessage(err, "The portal refused the merge."), type: "error" }),
  });
}

/** Close as done; the caller shows what it did. */
export function useCloseTask() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, body }: { id: string; body: CloseTaskRequest }) => deliveryApi.closeTask(id, body),
    onSettled: (_data, _err, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
    },
  });
}

export function useStopPhase() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (id: string) => deliveryApi.stopPhase(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
    onError: (err) => addToast({ title: "Could not stop the phase", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useAdvancePhase() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, autoStart }: { id: string; autoStart?: boolean }) =>
      deliveryApi.advancePhase(id, autoStart ?? false),
    onSuccess: (_data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      addToast({ title: "Approved", message: vars.autoStart ? "The next phase is starting." : "The task moves on.", type: "success" });
    },
    onError: (err) => addToast({ title: "Could not approve the phase", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

/** Fill in by hand's starting texts — fetched fresh each time the form opens, never from a cache. */
export function useHandoverForm(id: string, enabled: boolean) {
  return useQuery({
    queryKey: ["delivery", id, "handover-form"],
    queryFn: () => deliveryApi.handoverForm(id),
    enabled,
    staleTime: 0,
    gcTime: 0,
  });
}

/** Fill in by hand. A refusal is left to the form, which shows it beside the texts. */
export function useHandoverByHand() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, body }: { id: string; body: JiraHandoverByHand }) => deliveryApi.handoverByHand(id, body),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
  });
}

/** Replace in Jira or Keep as it is, for a hand-over field left as a person wrote it: the task's card is the answer. */
export function useDecideKeptHandoverField() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, field, replace }: { id: string; field: HandoverKeptView["field"]; replace: boolean }) =>
      deliveryApi.decideKeptHandoverField(id, field, replace),
    onSuccess: (task) => {
      qc.setQueryData(["delivery", task.id], task);
      qc.invalidateQueries({ queryKey: LIST_KEY });
    },
  });
}

/** Continue with Cruise or Take over, on a task Cruise stopped for a person. */
export function useNeedsHumanDecision() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, decision, comment }: { id: string; decision: "continue" | "take-over"; comment: string }) =>
      decision === "continue" ? deliveryApi.continueWithCruise(id, comment) : deliveryApi.takeOverFromCruise(id, comment),
    onSuccess: (task) => {
      qc.setQueryData(["delivery", task.id], task);
      qc.invalidateQueries({ queryKey: LIST_KEY });
    },
  });
}

export function useUpdatePhases() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, phases }: { id: string; phases: string[] }) =>
      deliveryApi.updatePhases(id, phases),
    onSuccess: (_data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
    },
  });
}

/** Phases a manager may hand to an agent. Manager-only endpoint, so it is not even asked for otherwise. */
export function useAssignablePhases(enabled: boolean) {
  return useQuery({
    queryKey: ["delivery", "assignable-phases"],
    queryFn: deliveryApi.assignablePhases,
    enabled,
    staleTime: 60_000,
  });
}

/** The agent registry, for the per-task executor picker. Same manager-only endpoint the Agents tab uses. */
export function useAgentsForAssignment(enabled: boolean) {
  return useQuery({
    queryKey: ["delivery", "agents"],
    queryFn: deliveryApi.listAgents,
    enabled,
    staleTime: 60_000,
  });
}

export function useUpdatePhaseExecutors() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, executors }: { id: string; executors: Record<string, string> }) =>
      deliveryApi.updatePhaseExecutors(id, executors),
    onSuccess: (_data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id] });
    },
  });
}

export function useRequestChanges() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, comment, repos }: { id: string; comment: string; repos?: string[] }) =>
      deliveryApi.requestChanges(id, comment, repos),
    onSuccess: (_data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id, "log"] });
    },
    onError: (err) => addToast({ title: "Could not request changes", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useQaRework() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, comment, repos }: { id: string; comment?: string; repos?: string[] }) =>
      deliveryApi.qaRework(id, comment, repos),
    onSuccess: (_data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id, "log"] });
    },
  });
}

export function useFullRework() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, fromPhase, comment, repos }: { id: string; fromPhase: DeliveryPhase; comment?: string; repos?: string[] }) =>
      deliveryApi.fullRework(id, fromPhase, comment, repos),
    onSuccess: (data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id, "log"] });
      if (data.warnings.length > 0) {
        addToast({ title: "Full rework finished with warnings", message: data.warnings.join("\n"), type: "warning" });
      }
    },
    onError: (e) => {
      addToast({ title: "Full rework failed", message: e instanceof Error ? e.message : String(e), type: "error" });
    },
  });
}

/**
 * Changes a phase's skills for a task: on or off, or the offered skills it turns off. The card shows the answer at once, and
 * a caller's own `onSuccess` runs then, not once every list is read again; a refusal is left to the caller, which shows it
 * beside the phase. A refused change may come from a project's skills read before somebody changed them: they are read again.
 */
export function useSetPhaseSkills() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, phase, change }: { id: string; phase: DeliveryPhase; change: PhaseSkillsChange }) =>
      deliveryApi.setPhaseSkills(id, phase, change),
    onSuccess: (task) => {
      qc.setQueryData(["delivery", task.id], task);
      void qc.invalidateQueries({ queryKey: LIST_KEY });
    },
    onError: () => void qc.invalidateQueries({ queryKey: SKILLS_KEY }),
  });
}

export function useDeleteDeliveryTask() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, cascade }: { id: string; cascade: boolean }) => deliveryApi.delete(id, cascade),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
    // A task whose start is still being prepared is refused with a 409 that says to try again in a minute.
    onError: (err) => addToast({ title: "Could not delete the task", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useSendDocToJira() {
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, phase, repo }: { id: string; phase: string; repo?: string }) =>
      deliveryApi.sendDocToJira(id, phase, repo),
    onSuccess: () => addToast({ title: "Sent to Jira", message: "The document is attached to the issue.", type: "success" }),
    onError: (err) => addToast({ title: "Could not send to Jira", message: apiErrorMessage(err, "Jira did not take the document."), type: "error" }),
  });
}

/**
 * Saves a person's edit of the document of the phase waiting for approval; the documents and the log refresh, then
 * `onSaved` is told. The handlers go to the mutation itself, not to a `mutate` call, whose callbacks are dropped once the
 * editor that saved is off the screen: a save is reported even when the person moved on before it finished.
 */
export function useEditPhaseDocument(
  id: string | null,
  handlers?: { onSaved?: (answer: PhaseDocumentEdit) => void; onFailed?: (e: unknown) => void },
) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { phase: string; repo: string; content: string; base: string }) =>
      deliveryApi.editDoc(id!, body.phase, body.repo, body.content, body.base),
    onSuccess: async (answer) => {
      await qc.invalidateQueries({ queryKey: ["delivery", id] });
      handlers?.onSaved?.(answer);
    },
    onError: (e) => handlers?.onFailed?.(e),
  });
}

/** Asks for a short summary of a phase document. Nothing is cached: every ask writes a new one. */
export function useSummarizeDoc() {
  return useMutation({
    mutationFn: ({ id, phase, repo }: { id: string; phase: string; repo: string }) => deliveryApi.summarizeDoc(id, phase, repo),
  });
}

/** Sync sources: Jira and GitHub intake together, one project lock. */
export function useSyncSources() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: () => deliveryApi.syncSources(),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
    onError: (err) =>
      addToast({ title: "Sync failed", message: apiErrorMessage(err, "Check the Jira and GitHub Issues settings."), type: "error" }),
  });
}

/** Links a GitHub issue or a Jira key to the task by hand. A refusal is left to the caller, shown beside the form. */
export function useLinkItem() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, item }: { id: string; item: string }) => deliveryApi.linkItem(id, item),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
  });
}

/** Drops a non-primary link of the task — different work for good. */
export function useUnlinkItem() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, linkId }: { id: string; linkId: string }) => deliveryApi.unlinkItem(id, linkId),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
  });
}

/** Folds an untouched task into another by its key; the task is deleted. A refusal is left to the caller. */
export function useDuplicateOf() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, key }: { id: string; key: string }) => deliveryApi.duplicateOf(id, key),
    onSuccess: () => qc.invalidateQueries({ queryKey: LIST_KEY }),
  });
}

export function useDeliveryConfig() {
  return useQuery({
    queryKey: ["delivery-config"],
    queryFn: deliveryApi.getConfig,
    staleTime: 60_000,
  });
}

/**
 * Why you may act on nothing in this project's Delivery — create a task, sync, chat — or null when you may: the server's rule
 * (`TaskActionPermission`), read off the project's config. Null while it loads; the server refuses all the same.
 */
export function useDeliveryRefusal(): string | null {
  const { data } = useDeliveryConfig();
  return data?.actionRefusal ?? null;
}

/**
 * Builds issue links from the configured Jira base instead of a hardcoded host. Returns undefined while
 * the config is loading or when the setting is empty — callers then render the key as plain text rather
 * than a link to nowhere.
 */
export function useJiraUrl() {
  const { data } = useDeliveryConfig();
  const base = data?.jiraBrowseUrl;
  return (issueKey: string) => (base ? `${base}/${issueKey}` : undefined);
}

export function useEngines() {
  return useQuery({
    queryKey: ["delivery-engines"],
    queryFn: deliveryApi.getEngines,
    staleTime: 60_000,
  });
}



export function useReposStatus() {
  return useQuery({
    queryKey: ["delivery", "repos-status"],
    queryFn: deliveryApi.reposStatus,
    refetchInterval: 5_000,
  });
}

/** Initialize repositories. A refusal — no GitHub organization set, one already running — is said in a toast and kept in `error` for the panel. */
export function useInitRepos() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: () => deliveryApi.initRepos(),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["delivery", "repos-status"] }),
    onError: (err) => addToast({ title: "Could not initialize the repositories", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

/** Refresh the clones; refused as `useInitRepos` is. */
export function useRefreshRepos() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: () => deliveryApi.refreshRepos(),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["delivery", "repos-status"] }),
    onError: (err) => addToast({ title: "Could not refresh the repositories", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useRepoAgentsFile(repo: string | null) {
  return useQuery({
    queryKey: ["delivery", "repo-agents-file", repo],
    queryFn: () => deliveryApi.repoAgentsFile(repo!),
    enabled: !!repo,
    staleTime: 30_000,
  });
}

/**
 * Generate a repository's AGENTS.md, or update the one the portal generated, with the engine the project has connected.
 * The start says which engine writes it. A refusal — no engine connected, a paused credential, a generation already
 * running, a file the repository commits — is said in a toast and kept in `error`, with the repository in `variables`, for
 * the row it belongs to.
 */
export function useGenerateAgentsFile() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (repo: string) => deliveryApi.generateAgentsFile(repo),
    onSuccess: (started, repo) => {
      qc.invalidateQueries({ queryKey: ["delivery", "repos-status"] });
      qc.invalidateQueries({ queryKey: ["delivery", "repo-agents-file", repo] });
      addToast({
        title: `${started.engine} is writing AGENTS.md for ${repo}`,
        message: "It runs in the repository's clone; the panel shows when it is done.",
        type: "info",
      });
    },
    onError: (err, repo) =>
      addToast({ title: `Could not generate AGENTS.md for ${repo}`, message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

/**
 * The statuses of Jira project [project] — the key on the settings page, saved or not yet —, asked once the key has stayed
 * the same for a moment, and never while it is empty. A refusal is final and says why: no connection, no such project.
 */
export function useJiraStatuses(project: string) {
  const key = useDebouncedValue(project.trim(), JIRA_KEY_SETTLES_MS);
  return useQuery({
    queryKey: ["delivery", "jira-statuses", key],
    queryFn: () => deliveryApi.jiraStatuses(key),
    enabled: key !== "",
    staleTime: 5 * 60_000,
    retry: false,
  });
}

/** How long a Jira project key typed by hand stays the same before its statuses are asked for. */
const JIRA_KEY_SETTLES_MS = 400;

export function useJiraProjects() {
  return useQuery({
    queryKey: ["delivery", "jira-projects"],
    queryFn: deliveryApi.jiraProjects,
    staleTime: 5 * 60_000,
  });
}

/**
 * The organization's members. Three reviewer pickers share one request through this query key, and the list
 * is worth holding: it changes about as often as the team does.
 */
export function useGithubMembers() {
  return useQuery({
    queryKey: ["delivery", "github-members"],
    queryFn: deliveryApi.githubMembers,
    staleTime: 10 * 60_000,
  });
}

/**
 * Every field on one issue. One Jira request, run only once [enabled] — the settings inspector
 * switches that on when the operator asks for a specific issue.
 */
export function useJiraFields(issueKey: string, enabled: boolean) {
  return useQuery({
    queryKey: ["delivery", "jira-fields", issueKey],
    queryFn: () => deliveryApi.jiraFields(issueKey),
    enabled,
    staleTime: 5 * 60_000,
    retry: false,
  });
}

export function useJiraIssueTypes() {
  return useQuery({
    queryKey: ["delivery", "jira-issue-types"],
    queryFn: deliveryApi.jiraIssueTypes,
    staleTime: 5 * 60_000,
  });
}

export function useTaskBugs(id: string | null) {
  return useQuery({
    queryKey: ["delivery", id, "bugs"],
    queryFn: () => deliveryApi.bugs(id!),
    enabled: !!id,
    staleTime: 60_000,
  });
}

/** Report bug on a task made in Cruise: the task's bug list shows it at once. */
export function useReportBug(id: string | null) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (bug: { title: string; description?: string }) => deliveryApi.reportBug(id!, bug),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["delivery", id, "bugs"] }),
  });
}

export function useBugFixes(id: string | null) {
  return useQuery({
    queryKey: ["delivery", id, "bugfixes"],
    queryFn: () => deliveryApi.bugFixes(id!),
    enabled: !!id,
    refetchInterval: 30_000,
  });
}

export function useRefreshBugFixes() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (id: string) => deliveryApi.refreshBugFixes(id),
    onSuccess: (data, id) => {
      qc.setQueryData(["delivery", id, "bugfixes"], data.bugFixes);
      // A completed fix moved its bug in Jira, and the Bugs tab lists Jira's statuses.
      qc.invalidateQueries({ queryKey: ["delivery", id, "bugs"] });
      // A refresh that read nothing must say so — otherwise an unchanged value reads as a verified one.
      if (data.problems.length > 0) addToast({ title: "Refresh could not read everything from GitHub", message: data.problems.join("\n"), type: "warning" });
    },
    onError: (err) => addToast({ title: "Could not refresh the bug-fix pull requests", message: apiErrorMessage(err, "The portal refused it."), type: "error" }),
  });
}

export function useRetryBugFix() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ taskId, bugKey }: { taskId: string; bugKey: string }) => deliveryApi.retryBugFix(taskId, bugKey),
    onSuccess: (_d, { taskId }) => {
      qc.invalidateQueries({ queryKey: ["delivery", taskId, "bugfixes"] });
    },
    onError: (err) => addToast({ title: "Retry refused", message: apiErrorMessage(err, "Could not retry the fix."), type: "error" }),
  });
}

export function useReworkBugFix() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ taskId, bugKey }: { taskId: string; bugKey: string }) => deliveryApi.reworkBugFix(taskId, bugKey),
    onSuccess: (data, { taskId }) => {
      qc.invalidateQueries({ queryKey: ["delivery", taskId, "bugfixes"] });
      if (!data.started) {
        addToast({ title: "Rework did not start", message: "The portal has no fix of this bug to rework any more.", type: "warning" });
      }
    },
    onError: (err) => addToast({ title: "Rework refused", message: apiErrorMessage(err, "Could not rework the fix."), type: "error" }),
  });
}

export function useFullReworkBugFix() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ taskId, bugKey, comment }: { taskId: string; bugKey: string; comment?: string }) =>
      deliveryApi.fullReworkBugFix(taskId, bugKey, comment),
    onSuccess: (data, { taskId }) => {
      qc.invalidateQueries({ queryKey: ["delivery", taskId, "bugfixes"] });
      if (data.warnings.length > 0) {
        addToast({ title: "Full rework finished with warnings", message: data.warnings.join("\n"), type: "warning" });
      }
    },
    onError: (err) => {
      addToast({ title: "Full rework failed", message: apiErrorMessage(err, "Could not start the fix over."), type: "error" });
    },
  });
}

export function useRequestBugFixChanges() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ taskId, bugKey, comment }: { taskId: string; bugKey: string; comment: string }) =>
      deliveryApi.requestBugFixChanges(taskId, bugKey, comment),
    onSuccess: (data, { taskId }) => {
      qc.invalidateQueries({ queryKey: ["delivery", taskId, "bugfixes"] });
      // The portal keeps the request with the fix even when no session could start on its pull request.
      if (!data.started) {
        addToast({
          title: "Changes saved, no session started",
          message: "No workspace or session slot was free, so nothing works on the fix's pull request yet. Your request is kept with the fix; try again later.",
          type: "warning",
        });
      }
    },
    onError: (err) =>
      addToast({ title: "Request changes refused", message: apiErrorMessage(err, "Could not request changes on the fix."), type: "error" }),
  });
}

export function useQaStatus(id: string, enabled: boolean) {
  return useQuery({
    queryKey: ["delivery", id, "qa-status"],
    queryFn: () => deliveryApi.qaStatus(id),
    enabled,
    staleTime: 15_000,
    retry: false,
  });
}

export function useStartQa() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: ({ id, mode, testServerNumber }: { id: string; mode: "MANUAL" | "AUTO"; testServerNumber?: number }) =>
      deliveryApi.startQa(id, mode, testServerNumber),
    onSuccess: (data, vars) => {
      qc.invalidateQueries({ queryKey: LIST_KEY });
      qc.invalidateQueries({ queryKey: ["delivery", vars.id, "qa-status"] });
      addToast({ title: "Start QA", message: data.message, type: "success" });
      if (data.warnings.length > 0) {
        addToast({ title: "Start QA finished with warnings", message: data.warnings.join("\n"), type: "warning" });
      }
    },
    onError: (e) => {
      addToast({ title: "Start QA failed", message: e instanceof Error ? e.message : String(e), type: "error" });
    },
  });
}
