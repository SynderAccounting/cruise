import { phaseLabels } from "@/features/delivery/phaseLabels";
import { cn } from "@/shared/ui/utils";
import { SKILL_PHASES, type SkillMarks, type SkillPhase } from "./types";

/** What Runs tests means, beside it. */
const RUNS_TESTS_HELP = "A project whose sessions run no tests skips it.";

/**
 * How the organization marks skill [name]: the phases it is suggested for — a chip each, pressed or not, where a project's
 * Use suggested phases offers it — and Runs tests, which a project whose sessions run none skips. [onChange] gets the marks
 * as they now are, the phases in their order; [disabled]: they stay as they are.
 */
export function MarkControls({
  name,
  value,
  disabled = false,
  onChange,
}: {
  name: string;
  value: SkillMarks;
  disabled?: boolean;
  onChange: (marks: SkillMarks) => void;
}) {
  const toggle = (phase: SkillPhase) => {
    const on = value.suggestedPhases.includes(phase);
    const suggestedPhases = SKILL_PHASES.filter((other) => (other === phase ? !on : value.suggestedPhases.includes(other)));
    onChange({ ...value, suggestedPhases });
  };
  return (
    <div className="mt-2 flex flex-wrap items-center gap-x-4 gap-y-1.5">
      <div role="group" aria-label={`Phases suggested for ${name}`} className="flex flex-wrap items-center gap-1.5">
        <span aria-hidden="true" className="mr-0.5 text-[13px] text-gray-600">
          Suggested for
        </span>
        {SKILL_PHASES.map((phase) => {
          const on = value.suggestedPhases.includes(phase);
          return (
            <button
              key={phase}
              type="button"
              aria-pressed={on}
              disabled={disabled}
              onClick={() => toggle(phase)}
              className={cn(
                "inline-flex min-h-11 items-center rounded-full border px-2.5 text-xs tablet:min-h-7",
                on ? "border-accent bg-accent-soft font-semibold text-link" : "border-border-strong bg-surface font-medium text-fg-2 hover:bg-gray-50",
                disabled && "cursor-not-allowed opacity-60 hover:bg-surface",
              )}
            >
              {phaseLabels[phase]}
            </button>
          );
        })}
      </div>
      <label title={RUNS_TESTS_HELP} className={cn("inline-flex min-h-11 items-center gap-2 text-[13px] text-gray-800 tablet:min-h-7", disabled ? "cursor-not-allowed opacity-60" : "cursor-pointer")}>
        <input
          type="checkbox"
          checked={value.needsTests}
          disabled={disabled}
          aria-label={`${name} runs tests`}
          onChange={(event) => onChange({ ...value, needsTests: event.target.checked })}
        />
        Runs tests
      </label>
    </div>
  );
}
