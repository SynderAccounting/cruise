import { cn } from "@/shared/ui/utils";
import type { NotificationCatalog } from "./api";
import { roleLabel } from "./model";

/** The roles invited into a task's channel when it opens, beside the people a message asks, who always are. */
export function InviteRoles({
  roles,
  invite,
  was,
  catalog,
  disabled,
  touch,
  onChange,
}: {
  roles: string[];
  invite: string[];
  /** The roles invited before the page's changes: what changed is marked. */
  was: string[];
  catalog: NotificationCatalog;
  disabled: boolean;
  touch: boolean;
  onChange: (invite: string[]) => void;
}) {
  return (
    <fieldset className="flex basis-full flex-wrap gap-2">
      <legend className="sr-only">Invite into the task's channel</legend>
      <label className={cn("inline-flex cursor-not-allowed items-center gap-2 rounded-lg border border-gray-200 bg-surface-2 px-2.5 text-[13px] text-gray-700", touch ? "h-11" : "h-8")}>
        <input type="checkbox" checked disabled aria-describedby="notifications-invite-always" className="h-4 w-4 accent-blue-600" />
        Everyone an answer is expected from
        <span id="notifications-invite-always" className="sr-only">
          — always invited
        </span>
      </label>
      {roles.map((role) => {
        const checked = invite.includes(role);
        return (
          <label
            key={role}
            className={cn(
              "inline-flex items-center gap-2 rounded-lg border px-2.5 text-[13px] text-gray-800",
              touch ? "h-11" : "h-8",
              checked !== was.includes(role) ? "border-amber-500 ring-3 ring-changed-ring" : "border-gray-200",
              disabled ? "cursor-not-allowed opacity-60" : "cursor-pointer",
            )}
          >
            <input
              type="checkbox"
              checked={checked}
              disabled={disabled}
              onChange={() => onChange(checked ? invite.filter((r) => r !== role) : [...invite, role])}
              className="h-4 w-4 accent-blue-600"
            />
            {roleLabel(catalog, role)}
          </label>
        );
      })}
    </fieldset>
  );
}
