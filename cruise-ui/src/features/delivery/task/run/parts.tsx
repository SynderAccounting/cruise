import { Lock } from "lucide-react";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import type { PhaseSkillsView } from "./taskSkills";

/**
 * An on/off switch of Run settings. [refusal]: why the person may not use it, said on hover and focus; [disabled]: it
 * cannot change, and why is said beside it ([describedBy]). Either way it keeps its focus and does nothing when pressed.
 */
export function RunSwitch({
  on,
  label,
  refusal = null,
  disabled = false,
  describedBy,
  touch,
  onChange,
}: {
  on: boolean;
  label: string;
  refusal?: string | null;
  disabled?: boolean;
  describedBy?: string;
  touch: boolean;
  onChange: (on: boolean) => void;
}) {
  const inert = !!refusal || disabled;
  return (
    <Refusal reason={refusal} side="left">
      {(refused) => (
        <button
          type="button"
          role="switch"
          aria-checked={on}
          aria-label={label}
          aria-describedby={describedBy}
          {...refused}
          aria-disabled={inert || undefined}
          onClick={() => !inert && onChange(!on)}
          className={cn("flex shrink-0 items-center", touch ? "h-11" : "h-8", inert && "cursor-not-allowed")}
        >
          <span
            className={cn(
              "flex items-center rounded-full p-[3px] transition-colors",
              touch ? "h-7 w-12" : "h-[22px] w-[38px]",
              on ? "justify-end bg-blue-600" : "justify-start bg-toggle-off",
              inert && "opacity-50",
            )}
          >
            <span className={cn("rounded-full bg-white shadow", touch ? "h-[22px] w-[22px]" : "h-4 w-4")} />
          </span>
        </button>
      )}
    </Refusal>
  );
}

/** A phase whose skills cannot change any more: a lock and its word — Done, Running — with the whole reason for a reader. */
export function LockBadge({ word, reason }: { word: string; reason: string }) {
  return (
    <span title={reason} className="inline-flex shrink-0 items-center gap-1.5 pt-0.5 text-[13px] text-faint">
      <Lock className="h-3.5 w-3.5" aria-hidden="true" />
      <span aria-hidden="true">{word}</span>
      <span className="sr-only">{reason}</span>
    </span>
  );
}

/** A phase's skills as chips: blue the ones that run, struck through the ones that do not, a required one marked. */
export function SkillChips({ view, label }: { view: PhaseSkillsView; label: string }) {
  return (
    <ul aria-label={`Skills of ${label}`} className="flex flex-wrap gap-1.5">
      {view.lines.map(({ skill, off }) => (
        <li
          key={skill.skillId}
          title={skill.description ?? undefined}
          className={cn(
            "inline-flex max-w-full items-baseline gap-1.5 rounded-full px-2.5 py-1 font-mono text-xs [overflow-wrap:anywhere]",
            off ? "bg-sunken text-faint line-through" : "bg-accent-soft text-link",
          )}
        >
          {skill.name}
          {skill.mode === "REQUIRE" && <span className="font-sans text-[11px] no-underline opacity-80">required</span>}
          {off && <span className="sr-only">, does not run</span>}
        </li>
      ))}
    </ul>
  );
}
