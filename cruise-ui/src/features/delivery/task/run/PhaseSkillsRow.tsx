import { useId, useRef, useState } from "react";
import { phaseLabels } from "../../phaseLabels";
import type { PhaseSkillsChange } from "../../api";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import { LockBadge, RunSwitch, SkillChips } from "./parts";
import { SkillChoicePanel } from "./SkillChoicePanel";
import { canChoose, offLines, phaseState, type PhaseSkillsView, type StateTone } from "./taskSkills";

const TONES: Record<StateTone, string> = {
  done: "text-success",
  running: "text-link",
  changed: "text-changed",
  plain: "text-muted",
  faint: "text-faint",
};

/**
 * One phase of a task in Run settings: its name and state, its skills — the ones that do not run struck through, with why —
 * and, until it starts, the switch of its skills and Change, which opens them for this task only. A running or done phase is
 * locked and says so. [error]: the server's refusal of the last change of this phase, said here as it words it.
 */
export function PhaseSkillsRow({
  view,
  engineName,
  refusal,
  touch,
  busy,
  error,
  onChange,
}: {
  view: PhaseSkillsView;
  engineName: (id: string) => string;
  /** Why the person may not change the task: the switch and Change say it. */
  refusal: string | null;
  touch: boolean;
  busy: boolean;
  error: string | null;
  /** Saves [change]; [after] runs once it is saved. */
  onChange: (change: PhaseSkillsChange, after?: () => void) => void;
}) {
  const [open, setOpen] = useState(false);
  const changeRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();
  const label = phaseLabels[view.phase];
  const state = phaseState(view, engineName);
  const choosable = canChoose(view);
  const expanded = open && choosable;
  const shown = view.stage !== "skipped" && view.lines.length > 0;
  return (
    <li className={cn("flex flex-col gap-2 py-3", view.stage === "open" && view.on && view.skipped.length > 0 && "-mx-4 bg-changed-soft/40 px-4")}>
      <div className="flex items-start justify-between gap-3">
        <span className="flex min-w-0 flex-col gap-0.5">
          <span className="text-sm font-semibold text-fg">{label}</span>
          <span className={cn("text-[13px] leading-snug", TONES[state.tone])}>{state.text}</span>
        </span>
        {view.stage === "done" || view.stage === "running" ? (
          <LockBadge
            word={view.stage === "done" ? "Done" : "Running"}
            reason={`${label} is ${view.stage === "done" ? "done" : "running"}: its skills cannot change now.`}
          />
        ) : (
          view.stage === "open" && (
            <span className="flex shrink-0 items-center gap-2">
              {choosable && (
                <Refusal reason={refusal}>
                  {(refused) => (
                    <button
                      ref={changeRef}
                      type="button"
                      aria-label={expanded ? `Done with the skills of ${label}` : `Change the skills of ${label}`}
                      aria-expanded={expanded}
                      aria-controls={expanded ? panelId : undefined}
                      {...refused}
                      onClick={() => !refusal && setOpen((value) => !value)}
                      className={cn(
                        "inline-flex items-center rounded-lg border border-border-strong bg-surface px-3 text-[13px] font-medium text-fg hover:bg-sunken",
                        touch ? "h-11" : "h-8",
                        refusal && "cursor-not-allowed opacity-60",
                      )}
                    >
                      {expanded ? "Done" : "Change"}
                    </button>
                  )}
                </Refusal>
              )}
              <RunSwitch
                on={view.on}
                label={`Skills in ${label}`}
                refusal={refusal}
                disabled={busy}
                touch={touch}
                onChange={(on) => {
                  if (!on) setOpen(false);
                  onChange({ enabled: on });
                }}
              />
            </span>
          )
        )}
      </div>
      {shown && <SkillChips view={view} label={label} />}
      {shown &&
        offLines(view, engineName).map((line) => (
          <p key={line} className="text-xs leading-snug text-faint">
            {line}
          </p>
        ))}
      {expanded && (
        <SkillChoicePanel
          id={panelId}
          view={view}
          touch={touch}
          busy={busy}
          onSkipped={(skipped) => onChange({ skipped })}
          onReset={() =>
            onChange({ skipped: [] }, () => {
              setOpen(false);
              changeRef.current?.focus();
            })
          }
        />
      )}
      {error && (
        <p role="alert" className="whitespace-pre-line text-[13px] leading-snug text-red-700">
          {error}
        </p>
      )}
    </li>
  );
}
