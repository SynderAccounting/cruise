import { Link } from "react-router-dom";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { Building2, Copy, Info, MoreHorizontal, RotateCcw, Undo2 } from "lucide-react";
import { useToast } from "@/shared/hooks/useToast";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";

const ITEM =
  "flex h-[var(--ctrl-h)] min-h-8 cursor-default select-none items-center gap-2.5 rounded-md px-2 text-[13px] text-gray-800 outline-none data-[highlighted]:bg-gray-100";

/**
 * A field's ⋯ menu: its key (selectable) with Copy key, Reset to the organization (or Remove default) where possible (Undo while
 * it waits), the whole description, and the way to the organization's settings for one of its keys. Always visible, so a
 * row never grows or jumps when the pointer passes over it.
 */
export function FieldMenu({
  settingKey,
  label,
  resetLabel,
  canReset,
  resetPending,
  orgKey,
  hasHelp,
  helpOpen,
  touch,
  onReset,
  onUndoReset,
  onToggleHelp,
}: {
  settingKey: string;
  label: string;
  /** "Reset to Acme" on a project's page, "Remove default" on the organization's. */
  resetLabel: string;
  canReset: boolean;
  resetPending: boolean;
  orgKey: boolean;
  hasHelp: boolean;
  helpOpen: boolean;
  touch: boolean;
  onReset: () => void;
  onUndoReset: () => void;
  onToggleHelp: () => void;
}) {
  const orgSlug = useOrgSlug();
  const addToast = useToast((s) => s.add);
  const copy = () => {
    navigator.clipboard?.writeText(settingKey).then(
      () => addToast({ title: "Key copied", message: settingKey, type: "success" }),
      () => addToast({ title: "Could not copy", message: settingKey, type: "error" }),
    );
  };

  return (
    <DropdownMenu.Root>
      <DropdownMenu.Trigger asChild>
        <button
          type="button"
          aria-label={`More actions for ${label}`}
          className={cn(
            "grid place-items-center rounded-lg text-gray-500 hover:bg-gray-100 hover:text-gray-900 data-[state=open]:bg-gray-100 data-[state=open]:text-gray-900",
            touch ? "h-11 w-11" : "h-8 w-8",
          )}
        >
          <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
        </button>
      </DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        <DropdownMenu.Content
          align="end"
          sideOffset={6}
          collisionPadding={8}
          className="z-50 w-64 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg"
        >
          <DropdownMenu.Label className="select-all break-all px-2 pb-2 pt-1 font-mono text-xs text-gray-600">{settingKey}</DropdownMenu.Label>
          <DropdownMenu.Item className={ITEM} onSelect={copy}>
            <Copy className="h-3.5 w-3.5 text-gray-500" aria-hidden="true" />
            Copy key
          </DropdownMenu.Item>
          {canReset && !resetPending && (
            <DropdownMenu.Item className={ITEM} onSelect={onReset}>
              <RotateCcw className="h-3.5 w-3.5 text-gray-500" aria-hidden="true" />
              {resetLabel}
            </DropdownMenu.Item>
          )}
          {resetPending && (
            <DropdownMenu.Item className={ITEM} onSelect={onUndoReset}>
              <Undo2 className="h-3.5 w-3.5 text-gray-500" aria-hidden="true" />
              Undo reset
            </DropdownMenu.Item>
          )}
          {hasHelp && (
            <DropdownMenu.Item className={ITEM} onSelect={onToggleHelp}>
              <Info className="h-3.5 w-3.5 text-gray-500" aria-hidden="true" />
              {helpOpen ? "Hide the description" : "Show the full description"}
            </DropdownMenu.Item>
          )}
          {orgKey && (
            <DropdownMenu.Item className={ITEM} asChild>
              <Link to={orgPath(orgSlug, "settings")}>
                <Building2 className="h-3.5 w-3.5 text-gray-500" aria-hidden="true" />
                Open organization settings
              </Link>
            </DropdownMenu.Item>
          )}
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  );
}
