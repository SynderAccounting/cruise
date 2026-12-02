import { cn } from "@/shared/ui/utils";
import { RunSwitch } from "./parts";
import { fixedBecause, withSkill, type PhaseSkillsView } from "./taskSkills";

/**
 * What Change opens: the project's skills for a phase, for this task only — an offered one with a switch, a required one on
 * and fixed, one the project skips off and fixed, each saying why — and Back to the project's choice while the task differs
 * from it. Every switch saves at once ([onSkipped]: the task's turned-off skills of the phase after it); [busy] while one does.
 */
export function SkillChoicePanel({
  id,
  view,
  touch,
  busy,
  onSkipped,
  onReset,
}: {
  id: string;
  view: PhaseSkillsView;
  touch: boolean;
  busy: boolean;
  onSkipped: (skipped: string[]) => void;
  onReset: () => void;
}) {
  return (
    <fieldset
      id={id}
      aria-busy={busy || undefined}
      className="m-0 flex min-w-0 flex-col rounded-[10px] border border-changed-border bg-changed-soft px-3 pb-1.5 pt-0.5"
    >
      <legend className="px-1 text-[13px] font-semibold text-changed">This task only</legend>
      {view.lines.map(({ skill, off }) => {
        const fixed = fixedBecause(skill, off);
        const noteId = `${id}-${skill.skillId}`;
        return (
          <label key={skill.skillId} className="flex min-w-0 items-start gap-2.5 py-1">
            <RunSwitch
              on={fixed ? off === null : off !== "TASK"}
              label={skill.name}
              disabled={!!fixed || busy}
              describedBy={noteId}
              touch={touch}
              onChange={(on) => onSkipped(withSkill(view, skill.skillId, on))}
            />
            <span className={cn("flex min-w-0 flex-col gap-0.5", touch ? "pt-2" : "pt-1")}>
              <span className={cn("font-mono text-[13px] font-semibold [overflow-wrap:anywhere]", fixed ? "text-muted" : "text-fg")} title={skill.description ?? undefined}>
                {skill.name}
              </span>
              <span id={noteId} className="text-[13px] leading-snug text-muted">
                {fixed ?? "Offered by the project"}
              </span>
            </span>
          </label>
        );
      })}
      {view.skipped.length > 0 && (
        <button
          type="button"
          onClick={() => !busy && onReset()}
          aria-disabled={busy || undefined}
          className={cn("self-start text-[13px] font-medium text-link hover:underline", touch ? "min-h-11" : "min-h-8", busy && "cursor-not-allowed opacity-60")}
        >
          Back to the project's choice
        </button>
      )}
    </fieldset>
  );
}
