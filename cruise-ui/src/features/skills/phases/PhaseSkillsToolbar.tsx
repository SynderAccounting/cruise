import { useState } from "react";
import { Sparkles } from "lucide-react";
import { useAuth } from "@/shared/hooks/useAuth";
import { cn } from "@/shared/ui/utils";
import { withSuggestions } from "../mapping";
import type { AvailableSkill, SkillMapping } from "../types";
import { InstallLink } from "./parts";

/**
 * Above the phases: Use suggested phases, which offers each ready skill of the library in the phases the organization's
 * managers marked it for, and says how many it added while the phases it made stand — there while a ready skill is marked
 * for one — and the way to install skills. [onChange] takes the phases it makes.
 */
export function PhaseSkillsToolbar({
  mapping,
  available,
  touch,
  onChange,
}: {
  mapping: SkillMapping;
  available: AvailableSkill[];
  touch: boolean;
  onChange: (mapping: SkillMapping) => void;
}) {
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  // The outcome of Use suggested phases, shown while the mapping it made stands.
  const [suggested, setSuggested] = useState<{ text: string; after: SkillMapping | null } | null>(null);
  const suggestions = available.some((skill) => skill.status === "READY" && skill.suggestedPhases.length > 0);
  if (!suggestions && !manager) return null;
  const applySuggestions = () => {
    const { mapping: next, added } = withSuggestions(mapping, available);
    if (added > 0) onChange(next);
    const text =
      added > 0
        ? `${added === 1 ? "1 skill" : `${added} skills`} offered where the library suggests ${added === 1 ? "it" : "them"}. Save changes keeps ${added === 1 ? "it" : "them"}.`
        : "Every skill is in the phases the library suggests already.";
    setSuggested({ text, after: added > 0 ? next : mapping });
  };
  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
      {suggestions && (
        <button
          type="button"
          onClick={applySuggestions}
          className={cn(
            "inline-flex items-center gap-1.5 rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-900 hover:bg-gray-50",
            touch ? "h-11" : "h-8",
          )}
        >
          <Sparkles className="h-3.5 w-3.5" aria-hidden="true" />
          Use suggested phases
        </button>
      )}
      {suggested && suggested.after === mapping && (
        <span role="status" className="text-[13px] text-gray-600">
          {suggested.text}
        </span>
      )}
      <InstallLink className="ml-auto" />
    </div>
  );
}
