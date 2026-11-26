import { ROLE_LABELS, type ProjectRole } from "@/shared/roles";
import { cn } from "@/shared/ui/utils";

/**
 * The roles of one project as 44 px toggles — the narrow access card's: each a checkbox in a chip, blue while ticked, grey
 * while the toggles are off, or while [lockedWhy] gives a reason for that role alone. [label] names the group for a screen
 * reader ("Roles in Web").
 */
export function RoleToggles({
  roles,
  value,
  disabled = false,
  lockedWhy,
  label,
  onChange,
}: {
  roles: readonly ProjectRole[];
  value: string[];
  disabled?: boolean;
  /** Why [role]'s toggle can't be changed; null where it can. */
  lockedWhy?: (role: ProjectRole) => string | null;
  label: string;
  onChange: (roles: string[]) => void;
}) {
  return (
    <div className="flex flex-wrap gap-2" role="group" aria-label={label}>
      {roles.map((role) => {
        const held = value.includes(role);
        const why = lockedWhy?.(role) ?? null;
        const off = disabled || why !== null;
        return (
          <label
            key={role}
            title={why ?? undefined}
            className={cn(
              "inline-flex h-11 items-center gap-2 rounded-full border px-4 text-sm font-medium",
              off
                ? "border-gray-200 text-gray-400"
                : held
                  ? "border-blue-600 bg-blue-50 text-blue-800"
                  : "border-gray-300 bg-surface text-gray-700",
              off ? "cursor-not-allowed" : "cursor-pointer",
            )}
          >
            <input
              type="checkbox"
              checked={held}
              disabled={off}
              onChange={(e) => onChange(e.target.checked ? [...value, role] : value.filter((r) => r !== role))}
              className="h-4 w-4 accent-blue-600"
            />
            {ROLE_LABELS[role]}
          </label>
        );
      })}
    </div>
  );
}
