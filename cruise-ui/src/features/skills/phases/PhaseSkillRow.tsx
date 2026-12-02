import { X } from "lucide-react";
import { Badge, Row } from "@/features/settings/notifications/parts";
import { Segmented } from "@/features/settings/workspace/SettingsSection";
import { cn } from "@/shared/ui/utils";
import { modeWord, type SkillFact } from "../mapping";
import { Pill, Warning } from "../parts";
import type { SkillMode } from "../types";

const MODES: { id: SkillMode; label: string }[] = [
  { id: "OFFER", label: "Offer" },
  { id: "REQUIRE", label: "Require" },
];

/**
 * A skill of a phase: its name, collection and description, whether it runs a script, what changed since the phases were
 * saved ([was]: its mode then, undefined when it was not there), and why the phase skips it ([skipped]); then how it is
 * used — Offer or Require — and Remove, or the mode alone for someone who only looks ([readOnly]). [fact]: what the page
 * knows of it, none for a skill gone from the library. [phaseLabel]: the phase's name.
 */
export function PhaseSkillRow({
  mode,
  fact,
  was,
  skipped,
  phaseLabel,
  readOnly,
  touch,
  onModeChange,
  onRemove,
}: {
  mode: SkillMode;
  fact: SkillFact | undefined;
  was: SkillMode | undefined;
  skipped: string | null;
  phaseLabel: string;
  readOnly: boolean;
  touch: boolean;
  onModeChange: (mode: SkillMode) => void;
  onRemove: () => void;
}) {
  const name = fact?.name ?? "A skill no longer in the library";
  return (
    <Row className={cn(was !== mode && "bg-changed-soft/40")}>
      <div className="min-w-0 flex-[1_1_260px]">
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <span className="font-mono text-[13px] font-semibold text-gray-900 [overflow-wrap:anywhere]">{name}</span>
          {fact && <span className="text-[13px] text-gray-500">{fact.collection}</span>}
          {fact?.hasScripts && <Pill tone="amber">runs a script</Pill>}
          {was === undefined ? <Badge tone="changed">added</Badge> : was !== mode && <Badge tone="changed">was {modeWord(was)}</Badge>}
        </div>
        {fact?.description && <p className="mt-0.5 text-[length:var(--help-size)] leading-snug text-gray-600">{fact.description}</p>}
        {skipped && <Warning>{skipped}</Warning>}
      </div>
      {readOnly ? (
        <Pill tone={mode === "REQUIRE" ? "blue" : "gray"}>{mode === "REQUIRE" ? "Required" : "Offered"}</Pill>
      ) : (
        <div className={cn("flex items-center gap-2", touch && "basis-full")}>
          <div className={cn(touch && "flex-1")}>
            <Segmented
              label={`How ${name} is used in ${phaseLabel}`}
              options={MODES}
              value={mode}
              grow={touch}
              touch={touch}
              onChange={(id) => onModeChange(id === "REQUIRE" ? "REQUIRE" : "OFFER")}
            />
          </div>
          <button
            type="button"
            aria-label={`Remove ${name} from ${phaseLabel}`}
            title={`Remove from ${phaseLabel}`}
            onClick={onRemove}
            className={cn(
              "grid shrink-0 place-items-center rounded-lg border border-gray-300 bg-surface text-gray-600 hover:bg-gray-50 hover:text-gray-900",
              touch ? "h-11 w-11" : "h-8 w-8",
            )}
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </button>
        </div>
      )}
    </Row>
  );
}
