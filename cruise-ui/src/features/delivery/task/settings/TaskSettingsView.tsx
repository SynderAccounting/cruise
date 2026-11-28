import { useState, type ReactNode } from "react";
import { AlertTriangle, ChevronRight, Layers, Pencil, RefreshCw } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { currentProject, useAuth } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { useToast } from "@/shared/hooks/useToast";
import { DialogActions, ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { cn } from "@/shared/ui/utils";
import { builtInDefault, DELIVERY_FIELDS, keyText } from "@/features/settings/fieldMeta";
import { SourceChip, ValueSummary } from "@/features/settings/SettingRow";
import { formatWhen, templateRefText } from "@/features/prompts/text";
import { ModelsByPhaseEditor } from "../../ModelsByPhaseEditor";
import type { EngineInfo } from "../../api";
import { useEngines } from "../../hooks";
import { phaseLabel } from "../../phaseLabels";
import type { TaskPhaseEngine, TaskPromptEntry, TaskSettingEntry, TaskSettings, TaskSettingValue, TaskSnapshotVersion } from "./api";
import { useEditTaskSettings, useTaskSettings, useUseProjectSettings } from "./hooks";
import { TaskPromptsSection } from "./TaskPromptsSection";
import { engineModelText, isKeptKey, keyName, MODELS_BY_PHASE, nameFromEmail, parsePhaseModels } from "./text";

/**
 * The settings sections the tab shows, above the prompts each session started with ([TaskPromptsSection]); the other
 * task-scoped settings the server sends are not shown for now.
 */
const GROUPS: { id: string; title: string }[] = [{ id: "ENGINE", title: "AI engine and model per phase" }];

/** The editor name `ValueSummary` expects for a key, from the Settings page's own field metadata. */
function editorOf(key: string): string {
  if (key === "delivery.reviewers-frontend") return "CUSTOM:github-users";
  if (keyText(key).options) return "MULTISELECT";
  const type = DELIVERY_FIELDS.find((field) => field.key === key)?.meta.type;
  return type === "toggle" ? "TOGGLE" : type === "json" ? "JSON" : "TEXT";
}

const chipKind = (from: TaskSettingValue["from"]) => (from === "PROJECT" ? "project" : from === "ORG" ? "org" : from === "PLATFORM" ? "platform" : "unset");

const differs = (a: TaskSettingValue, b: TaskSettingValue) => a.value !== b.value || a.from !== b.from;

/** A setting's value; none stored shows the built-in default where the page knows it. */
function ValueText({ settingKey, value }: { settingKey: string; value: TaskSettingValue }) {
  const summary = (text: string) => <ValueSummary editor={editorOf(settingKey)} settingKey={settingKey} value={text} hasValue secret={false} />;
  if (value.value !== null) return summary(value.value);
  const fallback = builtInDefault(settingKey);
  return fallback !== undefined ? (
    <span className="flex flex-wrap items-baseline gap-x-2">
      {summary(fallback)}
      <span className="text-xs text-muted">default</span>
    </span>
  ) : (
    <span className="text-sm italic text-muted">Default</span>
  );
}

/** The amber line under a row that differs from the start. */
function Changed({ children }: { children: ReactNode }) {
  return (
    <div className="mt-1.5 flex flex-wrap items-baseline gap-x-2 gap-y-0.5 rounded-lg border border-changed-border bg-changed-soft px-2.5 py-1.5 text-[13px] text-changed">
      <span className="font-semibold">Changed since the start</span>
      <span className="text-fg-2">
        at start: <span className="text-fg">{children}</span>
      </span>
    </div>
  );
}

/** One row: the label, the value and where it comes from, and below them what it was at the start when that differs. */
function Row({ label, phone, value, chip, changed }: { label: ReactNode; phone: boolean; value: ReactNode; chip?: ReactNode; changed?: ReactNode }) {
  return (
    <li className={cn("px-4 py-3", phone ? "flex flex-col gap-1" : "grid grid-cols-[minmax(0,240px)_minmax(0,1fr)] gap-x-4")}>
      <span className="text-[13px] font-medium text-fg-2">{label}</span>
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1">
          <div className="min-w-0">{value}</div>
          {chip}
        </div>
        {changed}
      </div>
    </li>
  );
}

function Group({ title, children, action }: { title: ReactNode; children: ReactNode; action?: ReactNode }) {
  return (
    <section className="overflow-hidden rounded-xl border border-border bg-surface">
      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 border-b border-border-soft px-4 py-2">
        <h3 className="flex flex-wrap items-center gap-2 text-[13px] font-semibold text-fg">{title}</h3>
        {action}
      </div>
      <ul className="divide-y divide-border-soft">{children}</ul>
    </section>
  );
}

/** Which phase the first start was: the first phase that ran. */
const firstRan = (phases: TaskPhaseEngine[]) => phases.find((p) => p.state === "RAN");

/** "Claude · opus", or "Default" for a phase nothing is set for. */
function phaseModelText(models: ReturnType<typeof parsePhaseModels>, phase: string, engines: EngineInfo[]): string {
  const m = models[phase] ?? models.Default;
  if (!m || (!m.provider && !m.model)) return "Default";
  return m.provider ? engineModelText(m.provider, m.model, null, engines) : (m.model as string);
}

/** One phase whose engine or model differs between what the task keeps and what the project holds now. */
interface PhaseDiff {
  label: string;
  kept: string;
  now: string;
}

/** The phases whose engine or model differs between what the task keeps (`next`) and the project now (`backend`). */
function phaseDiffs(entry: TaskSettingEntry, phases: TaskPhaseEngine[], engines: EngineInfo[]): PhaseDiff[] {
  const kept = parsePhaseModels(entry.next.value);
  const now = parsePhaseModels(entry.backend.value);
  const names = [...phases.map((p) => p.phase), ...Object.keys(kept), ...Object.keys(now)].filter((k, i, all) => k !== "Default" && all.indexOf(k) === i);
  const out = names
    .filter((phase) => phaseModelText(kept, phase, engines) !== phaseModelText(now, phase, engines))
    .map((phase) => ({ label: phase === "BugFix" ? "Bug fix" : phaseLabel(phase), kept: phaseModelText(kept, phase, engines), now: phaseModelText(now, phase, engines) }));
  if (out.length === 0 && (kept.Default || now.Default) && phaseModelText(kept, "Default", engines) !== phaseModelText(now, "Default", engines)) {
    out.push({ label: "Other phases", kept: phaseModelText(kept, "Default", engines), now: phaseModelText(now, "Default", engines) });
  }
  return out;
}

const refKey = (ref: TaskPromptEntry["next"]) => `${ref.source}|${ref.version ?? ""}|${ref.hash ?? ""}`;

/** One line of Differences: what the task keeps against what the project holds, and the button that takes the project's. */
interface DiffItem {
  key: string;
  title: string;
  lines: { label?: string; kept: string; now: string }[];
  /** Set for this task (reset) rather than kept from an earlier version of the project (use). */
  forTask: boolean;
}

/** What differs between the task and the project: kept items that differ, and items set for this task. */
function diffItems(data: TaskSettings, engines: EngineInfo[]): DiffItem[] {
  const items: DiffItem[] = [];
  const models = data.entries.find((e) => e.key === MODELS_BY_PHASE);
  if (models?.kept) {
    const phaseLines = phaseDiffs(models, data.phases, engines);
    if (models.setForTask) {
      items.push({
        key: models.key,
        title: keyName(models.key),
        lines: phaseLines.length > 0 ? phaseLines.map((p) => ({ label: p.label, kept: p.kept, now: p.now })) : [{ kept: "its own value", now: "the same phases" }],
        forTask: true,
      });
    } else if (phaseLines.length > 0) {
      items.push({ key: models.key, title: keyName(models.key), lines: phaseLines.map((p) => ({ label: p.label, kept: p.kept, now: p.now })), forTask: false });
    }
  }
  for (const p of data.prompts) {
    if (!p.kept) continue;
    if (p.setForTask) items.push({ key: p.key, title: keyName(p.key), lines: [{ kept: templateRefText(p.next), now: templateRefText(p.backend) }], forTask: true });
    else if (refKey(p.backend) !== refKey(p.next) && !(p.backend.source === "BUILTIN" && p.next.source === "BUILTIN"))
      items.push({ key: p.key, title: keyName(p.key), lines: [{ kept: templateRefText(p.next), now: templateRefText(p.backend) }], forTask: false });
  }
  return items;
}

/** "Use {Project}'s settings": the confirmation in the page, and what the server says when it refuses. */
function UseProjectButton({ taskId, projectName, version }: { taskId: string; projectName: string; version: number | null }) {
  const phone = useShellMode() === "phone";
  const addToast = useToast((s) => s.add);
  const use = useUseProjectSettings(taskId);
  const [open, setOpen] = useState(false);
  const close = () => {
    setOpen(false);
    use.reset();
  };
  const confirm = () =>
    use.mutate(undefined, {
      onSuccess: (data: TaskSettings) => {
        const now = data.snapshot?.version ?? null;
        setOpen(false);
        addToast(
          now !== null && now === version
            ? { title: "No change", message: `Already the same as ${projectName}'s settings.`, type: "info" }
            : { title: "Settings updated", message: `Saved as v${now}.`, type: "success" },
        );
      },
    });
  return (
    <>
      <button
        type="button"
        onClick={() => setOpen(true)}
        className={cn("inline-flex items-center justify-center rounded-lg border border-border bg-surface px-3 text-[13px] font-medium text-fg-2 hover:bg-surface-2", phone ? "min-h-11" : "py-1")}
      >
        Use {projectName}'s for all
      </button>
      {open && (
        <ResponsiveDialog
          title={`Use ${projectName}'s settings?`}
          description={`From the next session this task runs on ${projectName}'s current engine, models and prompts. A session running now keeps its own.`}
          onClose={close}
          alert
        >
          {use.error && <p className="whitespace-pre-line text-sm text-changed">{apiErrorMessage(use.error, `Could not take ${projectName}'s settings.`)}</p>}
          <DialogActions>
            <button type="button" onClick={close} className="rounded-lg bg-surface-2 px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
              Cancel
            </button>
            <button
              type="button"
              disabled={use.isPending}
              onClick={confirm}
              className="rounded-lg bg-accent px-4 py-2 text-sm font-medium text-white hover:opacity-90 disabled:opacity-50"
            >
              {use.isPending ? "Saving…" : `Use ${projectName}'s settings`}
            </button>
          </DialogActions>
        </ResponsiveDialog>
      )}
    </>
  );
}

/** The small button of a row or a section: a full-height tap target on a phone. */
const smallButton = (phone: boolean) =>
  cn("inline-flex items-center justify-center gap-1.5 rounded-lg border border-border bg-surface px-3 text-[13px] font-medium text-fg-2 hover:bg-surface-2 disabled:opacity-50", phone ? "min-h-11" : "py-1");

/** "Saved as v4", or "No change" when the server kept the version. */
function useSavedToast() {
  const addToast = useToast((s) => s.add);
  return (data: TaskSettings, before: number, same: string) => {
    const now = data.snapshot?.version ?? null;
    addToast(now !== null && now === before ? { title: "No change", message: same, type: "info" } : { title: "Settings updated", message: `Saved as v${now}.`, type: "success" });
  };
}

/**
 * Differences from the project: what the task keeps against what the project holds now (with the button that takes the
 * project's, one item at a time), and what was changed for this task alone. "Use {Project}'s for all" is the section's.
 */
function DifferencesSection({ taskId, data, engines, projectName }: { taskId: string; data: TaskSettings; engines: EngineInfo[]; projectName: string }) {
  const phone = useShellMode() === "phone";
  const edit = useEditTaskSettings(taskId);
  const saved = useSavedToast();
  const items = diffItems(data, engines);
  const version = data.snapshot?.version ?? 0;
  if (items.length === 0) return null;
  const take = (key: string) => {
    if (!data.snapshot) return;
    edit.mutate(
      { baseVersion: data.snapshot.version, useProject: [key] },
      { onSuccess: (now) => saved(now, version, `Already the same as ${projectName}'s.`) },
    );
  };
  const row = (item: DiffItem) => (
    <li key={item.key} className={cn("px-4 py-3", phone ? "flex flex-col gap-2" : "flex items-start justify-between gap-4")}>
      <div className="min-w-0">
        <div className="text-[13px] font-medium text-fg">{item.title}</div>
        <ul className="mt-0.5 flex flex-col gap-0.5 text-[13px] text-fg-2">
          {item.lines.map((line, i) => (
            <li key={i}>
              {line.label && <span className="font-medium text-fg">{line.label}: </span>}
              This task: <span className="text-fg">{line.kept}</span> · {projectName}{item.forTask ? "" : " now"}: <span className="text-fg">{line.now}</span>
            </li>
          ))}
        </ul>
      </div>
      {data.canEdit && (
        <button type="button" disabled={edit.isPending} onClick={() => take(item.key)} className={cn(smallButton(phone), "shrink-0")}>
          {edit.isPending && edit.variables?.useProject?.[0] === item.key ? "Saving…" : item.forTask ? `Reset to ${projectName}'s` : `Use ${projectName}'s`}
        </button>
      )}
    </li>
  );
  const kept = items.filter((i) => !i.forTask);
  const own = items.filter((i) => i.forTask);
  return (
    <Group
      title={
        <>
          Differences from {projectName}
          <span className="rounded-full bg-changed-soft px-2 text-[11px] font-semibold leading-[18px] text-changed">{items.length}</span>
        </>
      }
      action={data.snapshot && data.canUseProject && <UseProjectButton taskId={taskId} projectName={projectName} version={data.snapshot.version} />}
    >
      {kept.map(row)}
      {own.length > 0 && (
        <li className="bg-sunken px-4 py-1.5 text-xs font-semibold uppercase tracking-wide text-muted">Changed for this task · {own.length}</li>
      )}
      {own.map(row)}
      {edit.error && <li className="whitespace-pre-line px-4 py-3 text-sm text-changed">{apiErrorMessage(edit.error, `Could not take ${projectName}'s settings.`)}</li>}
    </Group>
  );
}

/** Edit of the task's own engine and model per phase: the same editor as the Settings page, for this task only. */
function EditModelsDialog({ taskId, entry, baseVersion, liveVersion, onClose }: { taskId: string; entry: TaskSettingEntry; baseVersion: number; liveVersion: number; onClose: () => void }) {
  const edit = useEditTaskSettings(taskId);
  const saved = useSavedToast();
  const normal = (text: string | null) => {
    try {
      return JSON.stringify(JSON.parse(text || "{}"));
    } catch {
      return text ?? "";
    }
  };
  const start = entry.next.value ?? "";
  const [value, setValue] = useState(start);
  const stale = liveVersion !== baseVersion;
  const unchanged = normal(value) === normal(start);
  const save = () =>
    edit.mutate(
      { baseVersion, modelsByPhase: value },
      {
        onSuccess: (now) => {
          saved(now, baseVersion, "Nothing changed.");
          onClose();
        },
      },
    );
  return (
    <ResponsiveDialog
      title="Engine and model for this task"
      description="For this task only. A running session keeps its model; the change applies from the next session."
      onClose={onClose}
      width={640}
      footer={
        <DialogActions>
          <button type="button" onClick={onClose} className="rounded-lg bg-surface-2 px-4 py-2 text-sm font-medium text-fg-2 hover:bg-sunken">
            Cancel
          </button>
          <button
            type="button"
            disabled={edit.isPending || stale || unchanged}
            onClick={save}
            className="rounded-lg bg-accent px-4 py-2 text-sm font-medium text-white hover:opacity-90 disabled:opacity-50"
          >
            {edit.isPending ? "Saving…" : "Save for this task"}
          </button>
        </DialogActions>
      }
    >
      {stale && <p className="text-sm text-changed">The task's settings changed since you opened this (now v{liveVersion}). Close this window and open it again.</p>}
      {edit.error && <p className="whitespace-pre-line text-sm text-changed">{apiErrorMessage(edit.error, "Could not save the settings.")}</p>}
      <ModelsByPhaseEditor value={value} onChange={setValue} disabled={edit.isPending} />
    </ResponsiveDialog>
  );
}

/** What a version records, in a sentence. */
function reasonText(v: TaskSnapshotVersion, projectName: string, startedPhase: string | null): string {
  const keys = v.changedKeys.filter(isKeptKey).map(keyName).join(", ");
  const tail = keys ? `: ${keys}` : "";
  switch (v.reason) {
    case "START":
      return `Taken when ${startedPhase ?? "the task"} started`;
    case "MID_TASK":
      return "Taken mid-task";
    case "USE_PROJECT":
      return `Took ${projectName}'s settings${tail}`;
    case "EDIT":
      return `Changed for this task${tail}`;
    case "PROJECT_APPLIED":
      return `${projectName}'s change applied${tail}`;
    default:
      return String(v.reason);
  }
}

/** The versions the task has had, newest first, folded away: a line says where it stands now. */
function HistorySection({ versions, projectName, startedPhase }: { versions: TaskSnapshotVersion[]; projectName: string; startedPhase: string | null }) {
  const phone = useShellMode() === "phone";
  const [open, setOpen] = useState(false);
  const sorted = [...versions].sort((a, b) => b.version - a.version);
  const latest = sorted[0];
  if (!latest) return null;
  const count = sorted.length;
  return (
    <section className="overflow-hidden rounded-xl border border-border bg-surface">
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        className={cn("flex w-full items-center gap-2 px-4 py-2.5 text-left hover:bg-surface-2", phone && "min-h-11")}
      >
        <ChevronRight className={cn("h-4 w-4 shrink-0 text-muted transition-transform", open && "rotate-90")} aria-hidden="true" />
        <span className="text-[13px] font-semibold text-fg">History</span>
        <span className="min-w-0 text-[13px] text-muted">
          v{latest.version} · {count} {count === 1 ? "version" : "versions"} · last change {formatWhen(latest.createdAt)} by {nameFromEmail(latest.createdBy)}
        </span>
      </button>
      {open && (
        <ul className="divide-y divide-border-soft border-t border-border-soft">
          {sorted.map((v) => (
            <li key={v.version} className="flex flex-col gap-0.5 px-4 py-3">
              <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
                <span className="rounded-md border border-control-border px-1.5 text-[11px] font-semibold leading-[18px] text-fg-2">v{v.version}</span>
                <span className="text-sm text-fg">{reasonText(v, projectName, startedPhase)}</span>
                {v === latest && <span className="rounded-full border border-blue-200 bg-accent-soft px-2 text-xs font-medium leading-[18px] text-link">Current</span>}
              </div>
              <div className="text-[13px] text-muted">
                {formatWhen(v.createdAt)} · {nameFromEmail(v.createdBy)} · {v.sessions} {v.sessions === 1 ? "session" : "sessions"}
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

/**
 * The Settings tab: what the task keeps against the project (Differences), the AI engine and model of each phase — as the
 * next session will use them, with Edit for this task alone — the prompt each session started with, and the versions.
 */
export function TaskSettingsView({ taskId }: { taskId: string }) {
  const phone = useShellMode() === "phone";
  const project = useAuth((s) => currentProject(s));
  const projectName = project?.name ?? "the project";
  const { data, error, isLoading, refetch } = useTaskSettings(taskId);
  const { data: engines = [] } = useEngines();
  const [editing, setEditing] = useState<{ base: number } | null>(null);

  if (isLoading)
    return (
      <p className="flex items-center justify-center gap-2 rounded-xl border border-border bg-surface p-6 text-sm text-muted">
        <RefreshCw className="h-4 w-4 animate-spin" /> Loading the settings…
      </p>
    );
  if (!data)
    return (
      <div className="rounded-xl border border-border bg-surface p-6 text-center text-sm">
        <p className="flex items-center justify-center gap-2 whitespace-pre-line text-changed">
          <AlertTriangle className="h-4 w-4" />
          {apiErrorMessage(error, "Could not load the settings")}
        </p>
        <button
          type="button"
          onClick={() => void refetch()}
          className={cn("mt-3 inline-flex items-center gap-1.5 rounded-lg border border-border px-3 text-xs font-medium text-fg-2 hover:bg-surface-2", phone ? "min-h-11" : "py-1.5")}
        >
          <RefreshCw className="h-3.5 w-3.5" /> Retry
        </button>
      </div>
    );

  const { snapshot, entries, phases } = data;
  const started = firstRan(phases);
  const taken = !snapshot
    ? `The task takes its settings from ${projectName} when it starts.`
    : [
        snapshot.reason === "MID_TASK"
          ? `Taken from ${projectName} mid-task, ${formatWhen(snapshot.createdAt)}`
          : `Taken from ${projectName} when ${started ? phaseLabel(started.phase) : "the task"} started, ${formatWhen(snapshot.createdAt)}`,
        `by ${nameFromEmail(snapshot.createdBy)}`,
      ].join(" · ");

  const groups = GROUPS.map((g) => ({
    ...g,
    entries: entries.filter((e) => e.group === g.id && !(g.id === "ENGINE" && e.key === MODELS_BY_PHASE)),
  }));
  const modelsEntry = entries.find((e) => e.key === MODELS_BY_PHASE);

  const entryRow = (e: TaskSettingEntry) => {
    const changed = !e.kept && e.snapshot !== null && differs(e.snapshot, e.next);
    return (
      <Row
        key={e.key}
        phone={phone}
        label={keyText(e.key).label}
        value={<ValueText settingKey={e.key} value={e.next} />}
        chip={<SourceChip kind={chipKind(e.next.from)} />}
        changed={changed && e.snapshot && <Changed><ValueText settingKey={e.key} value={e.snapshot} /></Changed>}
      />
    );
  };
  const phaseRow = (p: TaskPhaseEngine) => (
    <Row
      key={p.phase}
      phone={phone}
      label={p.phase === "BugFix" ? "Bug fix" : phaseLabel(p.phase)}
      value={
        p.runner === "EXTERNAL" || !p.engine ? (
          <span className="text-sm text-muted">{p.runner === "EXTERNAL" ? (p.agent ? `Agent ${p.agent}` : "External agent") : "—"}</span>
        ) : (
          <span className="text-sm text-gray-900">{engineModelText(p.engine, p.model, p.reportedModel, engines)}</span>
        )
      }
      chip={<span className="rounded-full border border-border px-2 text-xs font-medium leading-[18px] text-muted">{p.state === "RAN" ? "ran" : "next"}</span>}
    />
  );

  return (
    <div className="flex flex-col gap-3">
      <div className="rounded-xl border border-border bg-surface px-4 py-3">
        <div className="flex flex-wrap items-center gap-2 text-[15px] font-semibold text-fg">
          <Layers className="h-4 w-4 text-muted" aria-hidden="true" />
          Settings this task runs on
          {snapshot && <span className="rounded-md border border-blue-200 bg-accent-soft px-1.5 text-[11px] font-semibold leading-[18px] text-link">v{snapshot.version}</span>}
        </div>
        <p className="mt-0.5 text-[13px] text-muted">{taken}</p>
        {snapshot && (
          <p className="mt-2 rounded-lg bg-sunken px-3 py-2 text-xs text-muted">
            The engine and model of each phase and the prompt templates are kept at this task's version (v{snapshot.version}): a change to {projectName}'s settings does not reach it. Other settings follow {projectName}.
          </p>
        )}
      </div>
      <DifferencesSection taskId={taskId} data={data} engines={engines} projectName={projectName} />
      {groups.map((g) => {
        const rows = [
          ...(g.id === "ENGINE" ? phases.map(phaseRow) : []),
          ...g.entries.map(entryRow),
        ];
        if (g.id === "ENGINE" && modelsEntry && !modelsEntry.kept && modelsEntry.snapshot && differs(modelsEntry.snapshot, modelsEntry.next)) {
          rows.push(
            <li key="models-changed" className="px-4 pb-3">
              <Changed>
                <ValueText settingKey={MODELS_BY_PHASE} value={modelsEntry.snapshot} />
              </Changed>
            </li>,
          );
        }
        const editable = g.id === "ENGINE" && !!modelsEntry && !!snapshot && data.canEdit;
        return rows.length > 0 ? (
          <Group
            key={g.id}
            title={
              <>
                {g.title}
                {g.id === "ENGINE" && modelsEntry?.setForTask && (
                  <span className="rounded-full border border-changed-border bg-changed-soft px-2 text-[11px] font-medium leading-[18px] text-changed">set for this task</span>
                )}
              </>
            }
            action={
              editable && (
                <button type="button" onClick={() => setEditing({ base: snapshot.version })} className={smallButton(phone)}>
                  <Pencil className="h-3.5 w-3.5" aria-hidden="true" /> Edit
                </button>
              )
            }
          >
            {rows}
          </Group>
        ) : null;
      })}
      <TaskPromptsSection taskId={taskId} projectName={projectName} />
      <HistorySection versions={data.versions} projectName={projectName} startedPhase={started ? phaseLabel(started.phase) : null} />
      {editing && snapshot && modelsEntry && (
        <EditModelsDialog taskId={taskId} entry={modelsEntry} baseVersion={editing.base} liveVersion={snapshot.version} onClose={() => setEditing(null)} />
      )}
    </div>
  );
}
