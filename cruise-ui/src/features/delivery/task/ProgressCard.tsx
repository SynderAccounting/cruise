import { useState } from "react";
import { Lock, Sparkles } from "lucide-react";
import type { DeliveryPhase, DeliveryTask, PhaseGroupInfo } from "../api";
import { phaseLabels } from "../phaseLabels";
import { cn } from "@/shared/ui/utils";
import { Tooltip } from "@/shared/ui/Tooltip";
import { PhaseHintTooltip } from "./PhaseHintTooltip";
import { Refusal } from "@/shared/ui/Refusal";
import { formatDay, formatDuration, isQaPhase, PHASES, phaseRunnerHint, qaVerdictLabel, qaVerdictStyle, runnerName } from "./model";
import type { EngineInfo } from "../api";
import { useTaskSettings } from "./settings/hooks";
import { engineModelText } from "./settings/text";
import type { NowTone, TaskFacts } from "./state";

type StepState = "done" | "current" | "turn" | "failed" | "future" | "skipped";

interface Step {
  phase: DeliveryPhase;
  state: StepState;
  meta: string;
  metaHint?: string;
  tag?: { text: string; tone: string; hint?: string };
  /** The task runs the phase with the project's skills. */
  skillsOn: boolean;
  hasDoc: boolean;
  /** "Claude · opus": the engine and model the phase ran on, or would run on next; none for a skipped or QA phase. */
  engine: string | null;
  /** The phase being worked on: its engine line takes the stronger text color. */
  current: boolean;
  /** The switch of Edit phases: whether it may change, and what it would do or why not. */
  toggle: { enabled: boolean; switchable: boolean; hint: string; label: string };
}

interface Group {
  key: string;
  label: string;
  dates: string | null;
  steps: Step[];
}

/**
 * What a phase's switch would do — and, when it is locked, why. Skipping is easy to misread as "undo this phase", so the
 * wording says plainly that it only decides what still runs.
 */
function toggleHint(
  phase: DeliveryPhase,
  s: { enabled: boolean; editable: boolean; canEditPhases: boolean; started: boolean; done: boolean; behind: boolean },
): string {
  const label = phaseLabels[phase];
  if (s.editable) {
    if (s.enabled) {
      return `Turn off to skip ${label}: the task will go straight past it. Nothing already produced is deleted — this only decides what still runs.`;
    }
    return s.behind
      ? `Turn on to run ${label} after all: nothing has run yet, so the task goes back to it.`
      : `Turn on to run ${label} after all: it goes back into this task's sequence.`;
  }
  if (!s.canEditPhases) return "The phase list can only be changed while nothing is running and the task is not done.";
  if (s.started) return `${label} has already started — it cannot be skipped now.`;
  if (s.done) return `${label} has already run — skipping it would change nothing that happened.`;
  return `The task is already past ${label} — enabling it now would never run it.`;
}

function buildGroups(t: DeliveryTask, groups: PhaseGroupInfo[], qa: boolean, f: TaskFacts, tone: NowTone, engines: EngineInfo[], docPhases: Set<string>, engineLines: Map<string, string>, isPending: boolean): Group[] {
  const currentIdx = PHASES.indexOf(t.phase);
  const nowIso = new Date().toISOString();
  return groups
    .filter((g) => qa || g.group !== "QA")
    .map((g) => {
      const visible = g.phases.filter((p) => PHASES.includes(p));
      const timings = visible.map((p) => t.phaseTimings.find((x) => x.phase === p)).filter((x) => x?.startedAt);
      const first = timings[0]?.startedAt ?? null;
      const lastDone = [...timings].reverse().find((x) => x?.completedAt)?.completedAt ?? null;
      const ongoing = visible.includes(t.phase) && !f.isDone;
      const dates = !first ? null : ongoing ? `from ${formatDay(first)}` : lastDone && formatDay(lastDone) !== formatDay(first) ? `${formatDay(first)} – ${formatDay(lastDone)}` : formatDay(first);
      const steps = visible.map((p): Step => {
        const enabled = t.phases.includes(p);
        const pIdx = PHASES.indexOf(p);
        const timing = t.phaseTimings.find((x) => x.phase === p);
        const started = timing?.startedAt != null;
        const isCurrent = enabled && pIdx === currentIdx && !f.isDone;
        const isDoneStep = enabled && (pIdx < currentIdx || f.isDone);
        const state: StepState = !enabled
          ? "skipped"
          : isDoneStep
            ? "done"
            : isCurrent
              ? tone === "amber"
                ? "turn"
                : tone === "red"
                  ? "failed"
                  : "current"
              : "future";
        const runner = t.phaseRunners[p];
        const who = runner ? runnerName(runner) : p === "PREPARATION" && t.qaAgentName ? "QA agent" : p === "TESTING" && isCurrent && t.qaHandedOverAt ? (t.qaTester ?? "people") : null;
        const duration = timing?.startedAt ? formatDuration(timing.startedAt, timing.completedAt ?? (isCurrent ? nowIso : null)) : null;
        const meta =
          state === "skipped"
            ? "skipped"
            : state === "future"
              ? p === "REVIEW"
                ? "follows Implement"
                : isQaPhase(p)
                  ? "QA"
                  : t.phaseExecutors[p]
                    ? t.phaseExecutors[p] === "local"
                      ? "Local"
                      : t.phaseExecutors[p].replace(/^external:?/, "") || "any agent"
                    : ""
              : [duration, state === "turn" ? "your turn" : who].filter(Boolean).join(" · ");
        // The badge a QA agent's verdict leaves under its phase, or Research's open conflicts.
        const verdict = t.qaAgentResolutionPhase === p ? t.qaAgentResolution : null;
        const tag = verdict
          ? { text: qaVerdictLabel[verdict], tone: qaVerdictStyle[verdict] }
          : p === "RESEARCH" && t.researchConflicts
            ? { text: "needs clarification", tone: "bg-amber-100 text-amber-700" }
            : undefined;
        // Only the future is editable: a phase that has run cannot be un-run. A skipped phase before the current one is
        // still ahead of the task while nothing from it up to the current phase has run — the server's rule.
        const behind =
          !enabled &&
          pIdx < currentIdx &&
          t.phaseStatus === "PENDING" &&
          t.phaseTimings.every((x) => x.startedAt === null || PHASES.indexOf(x.phase) < pIdx || PHASES.indexOf(x.phase) > currentIdx);
        const editable = f.canEditPhases && (behind || (pIdx >= currentIdx && !(pIdx === currentIdx && started)));
        const lastOn = enabled && t.phases.length <= 1;
        const locked = !editable || lastOn;
        return {
          phase: p,
          state,
          meta,
          metaHint: runner ? phaseRunnerHint(runner, engines) : undefined,
          tag,
          skillsOn: t.skillPhases.includes(p),
          hasDoc: docPhases.has(p),
          engine: state === "skipped" || isQaPhase(p) ? null : (engineLines.get(p) ?? null),
          current: state === "current" || state === "turn" || state === "failed",
          toggle: {
            enabled,
            switchable: !locked && !isPending,
            hint: editable && lastOn ? "At least one phase must stay on." : toggleHint(p, { enabled, editable, canEditPhases: f.canEditPhases, started, done: isDoneStep, behind }),
            label: !enabled ? "Skipped" : isDoneStep ? "Ran" : started ? "Started" : "Runs",
          },
        };
      });
      return { key: g.group, label: g.label, dates, steps };
    })
    .filter((g) => g.steps.length > 0);
}

/** The dot of a step: a tick when done, a ring with a dot for the current one, hollow ahead, dashed when skipped. */
function Dot({ state }: { state: StepState }) {
  const ring = "grid h-[18px] w-[18px] shrink-0 place-items-center rounded-full";
  if (state === "done")
    return (
      <span aria-hidden="true" className={cn(ring, "bg-green-600")}>
        <span className="-mt-0.5 h-2 w-1 rotate-45 border-b-2 border-r-2 border-white" />
      </span>
    );
  if (state === "current" || state === "turn" || state === "failed") {
    const color = state === "turn" ? "border-amber-600 bg-amber-600" : state === "failed" ? "border-red-600 bg-red-600" : "border-blue-600 bg-blue-600";
    return (
      <span aria-hidden="true" className={cn(ring, "border-2 bg-surface", color.split(" ")[0])}>
        <span className={cn("h-1.5 w-1.5 rounded-full", color.split(" ")[1])} />
      </span>
    );
  }
  if (state === "skipped") return <span aria-hidden="true" className={cn(ring, "border-2 border-dashed border-faint")} />;
  return <span aria-hidden="true" className={cn(ring, "border-2 border-border-strong bg-surface")} />;
}

const HIGHLIGHT: Partial<Record<StepState, string>> = {
  current: "bg-blue-50 ring-1 ring-inset ring-blue-200 [&_.nm]:text-blue-700 [&_.nm]:font-semibold [&_.mt]:text-blue-700",
  turn: "bg-amber-50 ring-1 ring-inset ring-amber-300 [&_.nm]:text-amber-800 [&_.nm]:font-semibold [&_.mt]:text-amber-800",
  failed: "bg-red-50 ring-1 ring-inset ring-red-200 [&_.nm]:text-red-700 [&_.nm]:font-semibold [&_.mt]:text-red-700",
};

function Switch({ step, onToggle }: { step: Step; onToggle: (p: DeliveryPhase) => void }) {
  const { enabled, switchable, hint, label } = step.toggle;
  return (
    <Tooltip content={hint} side="left">
      <button
        type="button"
        role="switch"
        aria-checked={enabled}
        aria-disabled={!switchable}
        aria-label={`Run ${phaseLabels[step.phase]}`}
        onClick={() => switchable && onToggle(step.phase)}
        className={cn("inline-flex min-h-[28px] shrink-0 items-center gap-1.5", switchable ? "cursor-pointer" : "cursor-not-allowed")}
      >
        <span className={cn("relative inline-block h-4 w-7 shrink-0 rounded-full transition-colors", enabled ? (switchable ? "bg-blue-600" : "bg-blue-200") : switchable ? "bg-toggle-off" : "bg-gray-200")}>
          <span className={cn("absolute top-0.5 h-3 w-3 rounded-full bg-white shadow-sm transition-[left]", enabled ? "left-3.5" : "left-0.5")} />
        </span>
        <span className={cn("inline-flex items-center gap-0.5 text-[11px] font-medium", switchable ? "text-fg-2" : "text-faint")}>
          {!switchable && <Lock className="h-3 w-3" aria-hidden="true" />}
          {label}
        </span>
      </button>
    </Tooltip>
  );
}

function StepRow({ step, editing, onToggle, onOpenDoc }: { step: Step; editing: boolean; onToggle: (p: DeliveryPhase) => void; onOpenDoc: (p: DeliveryPhase) => void }) {
  const name = (
    <PhaseHintTooltip phase={step.phase}>
      <span className={cn("nm text-sm font-medium", step.state === "skipped" && "text-faint line-through", step.state === "future" && "text-muted")}>
        {phaseLabels[step.phase]}
        {step.skillsOn && step.state !== "skipped" && <Sparkles className="ml-1 inline h-3 w-3 text-purple-700" aria-label="Skills on" />}
      </span>
    </PhaseHintTooltip>
  );
  const main = (
    <>
      <Dot state={step.state} />
      <span className="flex min-w-0 flex-1 flex-col items-start gap-0.5">
        {name}
        {step.engine && <span className={cn("max-w-full truncate text-xs", step.current ? "text-fg-2" : "text-muted")}>{step.engine}</span>}
        {step.tag && <span className={cn("rounded px-1.5 text-xs leading-[18px]", step.tag.tone)}>{step.tag.text}</span>}
      </span>
    </>
  );
  return (
    <li className={cn("flex items-center gap-2.5 rounded-lg px-2 py-1.5", HIGHLIGHT[step.state])}>
      {step.hasDoc && !editing ? (
        <button type="button" onClick={() => onOpenDoc(step.phase)} title={`Open the ${phaseLabels[step.phase]} document`} className="flex min-w-0 flex-1 items-center gap-2.5 text-left">
          {main}
        </button>
      ) : (
        <span className="flex min-w-0 flex-1 items-center gap-2.5">{main}</span>
      )}
      {editing ? (
        <Switch step={step} onToggle={onToggle} />
      ) : (
        step.meta && (
          <Tooltip content={step.metaHint ?? null} side="left">
            <span className="mt text-right text-xs text-faint">{step.meta}</span>
          </Tooltip>
        )
      )}
    </li>
  );
}

/**
 * Progress: the phases in their groups, each with how long it took and who ran it. A rail on a computer, a
 * line of all phases on a tablet, the current group with "Show all" on a phone. Edit phases puts a switch on each phase:
 * only the future may change, and one phase always stays on. A phase with a document opens it.
 */
export function ProgressCard({
  task,
  groups,
  qa,
  facts,
  tone,
  engines,
  docPhases,
  variant,
  isPending,
  onToggle,
  onOpenDoc,
}: {
  task: DeliveryTask;
  groups: PhaseGroupInfo[];
  qa: boolean;
  facts: TaskFacts;
  tone: NowTone;
  engines: EngineInfo[];
  docPhases: Set<string>;
  variant: "rail" | "line" | "phone";
  isPending: boolean;
  onToggle: (p: DeliveryPhase) => void;
  onOpenDoc: (p: DeliveryPhase) => void;
}) {
  const [editing, setEditing] = useState(false);
  const [all, setAll] = useState(false);
  const { data: settings } = useTaskSettings(task.id);
  const engineLines = new Map(
    (settings?.phases ?? []).filter((p) => p.engine).map((p) => [p.phase, engineModelText(p.engine!, p.model, p.reportedModel, engines)] as const),
  );
  const built = buildGroups(task, groups, qa, facts, tone, engines, docPhases, engineLines, isPending);
  const steps = built.flatMap((g) => g.steps);
  const doneCount = steps.filter((s) => s.state === "done").length;
  const isEditing = editing && facts.canEditPhases && !task.actionRefusal;
  const head = (
    <div className={cn("flex items-center justify-between gap-2", variant === "rail" ? "px-1" : "border-b border-border-soft px-4 py-3")}>
      <h2 className="text-[15px] font-semibold text-fg">
        Progress {variant !== "rail" && <span className="font-normal text-muted">· {facts.isDone ? "done" : `${doneCount} of ${steps.filter((s) => s.state !== "skipped").length}`}</span>}
      </h2>
      {facts.canEditPhases && (
        <Refusal reason={task.actionRefusal} side="bottom">
          {(refused) => (
            <button
              type="button"
              {...refused}
              onClick={() => !task.actionRefusal && setEditing((v) => !v)}
              className={cn("text-[13px] font-medium", task.actionRefusal ? "cursor-not-allowed text-faint" : "text-link hover:underline")}
            >
              {isEditing ? "Done" : "Edit phases"}
            </button>
          )}
        </Refusal>
      )}
    </div>
  );
  const note = isEditing && (
    <p className="px-3 pb-1 pt-2 text-xs text-faint">
      Turn a phase off to skip it, or on to bring it back — nothing it already produced is deleted. Phases that ran or started are locked, and at least one phase stays on.
    </p>
  );

  if (variant === "line" && !isEditing) {
    const columns = steps.length;
    return (
      <section aria-label="Progress" className="overflow-hidden rounded-xl border border-border bg-surface">
        {head}
        <div className="grid gap-1.5 px-4 pb-3.5 pt-3" style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}>
          {built.map((g) => (
            <div key={g.key} className="truncate border-b border-border-soft pb-1 text-[11px] font-bold uppercase tracking-wider text-muted" style={{ gridColumn: `span ${g.steps.length}` }}>
              {g.label}
              {g.dates && ` · ${g.dates}`}
            </div>
          ))}
          {steps.map((s) => {
            const cell = (
              <>
                <Dot state={s.state} />
                <b className={cn("max-w-full truncate text-[13px] font-semibold", s.state === "skipped" && "text-faint line-through", s.state === "future" && "font-medium text-muted")}>{phaseLabels[s.phase]}</b>
                <span className="max-w-full truncate text-[11px]">{s.meta || " "}</span>
                {s.engine && <span className={cn("max-w-full truncate text-[11px]", s.current ? "text-fg-2" : "text-muted")}>{s.engine}</span>}
              </>
            );
            const classes = cn("flex min-w-0 flex-col items-start gap-1 rounded-lg p-2 text-left text-faint", HIGHLIGHT[s.state]);
            return s.hasDoc ? (
              <button key={s.phase} type="button" onClick={() => onOpenDoc(s.phase)} title={`Open the ${phaseLabels[s.phase]} document`} className={classes}>
                {cell}
              </button>
            ) : (
              <div key={s.phase} className={classes}>
                {cell}
              </div>
            );
          })}
        </div>
      </section>
    );
  }

  const currentGroup = built.find((g) => g.steps.some((s) => s.state === "current" || s.state === "turn" || s.state === "failed")) ?? built[built.length - 1];
  const shown = variant === "phone" && !all && !isEditing ? built.filter((g) => g === currentGroup) : built;
  return (
    <section aria-label="Progress" className={cn("overflow-hidden rounded-xl border border-border bg-surface", variant === "rail" ? "px-3 pb-2.5 pt-3.5" : "")}>
      {head}
      <div className={variant === "rail" ? "" : "px-3 pb-2"}>
        {shown.map((g) => (
          <div key={g.key}>
            <h3 className="mx-1 mb-1 mt-3 flex justify-between gap-2 text-xs font-bold uppercase tracking-wider text-muted">
              <span>{g.label}</span>
              {g.dates && <span className="font-medium normal-case tracking-normal">{g.dates}</span>}
            </h3>
            <ol className="flex flex-col gap-0.5">
              {g.steps.map((s) => (
                <StepRow key={s.phase} step={s} editing={isEditing} onToggle={onToggle} onOpenDoc={onOpenDoc} />
              ))}
            </ol>
          </div>
        ))}
        {variant === "phone" && !isEditing && built.length > 1 && (
          <button type="button" onClick={() => setAll((v) => !v)} className="mx-1 mt-2 h-11 text-sm font-medium text-link">
            {all ? "Show the current group" : `Show all ${steps.length} phases`}
          </button>
        )}
      </div>
      {note}
    </section>
  );
}
