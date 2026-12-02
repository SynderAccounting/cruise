import { Plus } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import type { AvailableSkill } from "../types";

/**
 * Add a skill: the library's ready skills a phase does not have yet, by collection; a pick offers it there. One whose name
 * the project gives another collection's skill already is shown, not offered, saying so. [label]: the phase's name.
 */
export function AddSkillPicker({
  label,
  skills,
  owners,
  touch,
  onAdd,
}: {
  label: string;
  skills: AvailableSkill[];
  /** The skill the project gives each name to, by the name in lower case. */
  owners: Map<string, string>;
  touch: boolean;
  onAdd: (skillId: string) => void;
}) {
  const byCollection = new Map<string, AvailableSkill[]>();
  for (const skill of skills) byCollection.set(skill.collection, [...(byCollection.get(skill.collection) ?? []), skill]);
  return (
    <label
      className={cn(
        "relative inline-flex items-center gap-1.5 rounded-lg border border-dashed border-control-border bg-surface px-3 text-[13px] font-semibold text-link hover:bg-gray-50 focus-within:ring-2 focus-within:ring-blue-500",
        touch ? "h-11" : "h-8",
      )}
    >
      <Plus className="h-3.5 w-3.5" aria-hidden="true" />
      Add a skill
      <select
        value=""
        onChange={(event) => event.target.value && onAdd(event.target.value)}
        aria-label={`Add a skill to ${label}`}
        className="absolute inset-0 cursor-pointer opacity-0"
      >
        <option value="">Choose a skill…</option>
        {[...byCollection.entries()].map(([collection, list]) => (
          <optgroup key={collection} label={collection}>
            {list.map((skill) => {
              const taken = (owners.get(skill.name.toLowerCase()) ?? skill.skillId) !== skill.skillId;
              return (
                <option key={skill.skillId} value={skill.skillId} disabled={taken}>
                  {taken ? `${skill.name} — the project has another collection's ${skill.name}` : skill.name}
                </option>
              );
            })}
          </optgroup>
        ))}
      </select>
    </label>
  );
}
