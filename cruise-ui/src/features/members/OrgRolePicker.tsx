import { ORG_ROLE_LABELS } from "@/shared/roles";
import { cn } from "@/shared/ui/utils";
import type { OrgRole } from "./api";

const ORG_ROLES: { value: OrgRole; label: string; hint: string }[] = [
  { value: "MEMBER", label: ORG_ROLE_LABELS.MEMBER, hint: "Works in the projects below." },
  { value: "MANAGER", label: ORG_ROLE_LABELS.MANAGER, hint: "Also runs people, projects and settings." },
];

/** Member or Manager, each with what it means: the organization role a manager gives. */
export function OrgRolePicker({ name, value, onChange }: { name: string; value: OrgRole; onChange: (role: OrgRole) => void }) {
  return (
    <fieldset className="min-w-0">
      <legend className="mb-2 text-base font-semibold text-gray-900">Organization role</legend>
      <div className="flex flex-wrap gap-3">
        {ORG_ROLES.map((role) => (
          <label
            key={role.value}
            className={cn(
              "flex flex-[1_1_220px] cursor-pointer items-start gap-2.5 rounded-lg border px-3.5 py-3",
              value === role.value ? "border-blue-300 bg-blue-50" : "border-gray-300 bg-surface",
            )}
          >
            <input
              type="radio"
              name={name}
              checked={value === role.value}
              onChange={() => onChange(role.value)}
              className="mt-1 h-4 w-4 shrink-0 accent-blue-600"
            />
            <span>
              <span className="block text-sm font-medium text-gray-900">{role.label}</span>
              <span className="block text-[13px] text-gray-600">{role.hint}</span>
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}
