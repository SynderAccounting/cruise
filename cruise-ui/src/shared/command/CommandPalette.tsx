import { useRef, useState } from "react";
import * as Dialog from "@radix-ui/react-dialog";
import { Command } from "cmdk";
import { CornerDownLeft, FileText, LayoutList, Search, SlidersHorizontal } from "lucide-react";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { cn } from "@/shared/ui/utils";
import { useCommandPalette, type CommandGroup, type CommandItem, type CommandSource } from "./commands";

const ICONS = { page: FileText, section: LayoutList, setting: SlidersHorizontal } as const;

/**
 * The ⌘K search: one box over every [sources] group — the portal's pages, the settings' sections and every
 * setting by its name, key, value or help — best match first. ↑↓ move, ↵ opens, Esc closes; a phone gets it full screen
 * with Cancel. Picking a result closes it and leaves the focus to wherever the result went.
 */
export function CommandPalette({ sources }: { sources: CommandSource[] }) {
  const open = useCommandPalette((s) => s.open);
  const setOpen = useCommandPalette((s) => s.setOpen);
  const phone = useShellMode() === "phone";
  // Closing gives the focus back to where it was when the search opened (Radix would look for a Dialog.Trigger, and the
  // search has many ways in) — unless a result was picked: that moves the focus itself, to a setting's control say.
  const returnTo = useRef<HTMLElement | null>(null);
  const picked = useRef(false);

  return (
    <Dialog.Root open={open} onOpenChange={setOpen}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-50 bg-black/40 dark:bg-black/70" />
        <Dialog.Content
          aria-describedby={undefined}
          onOpenAutoFocus={() => {
            returnTo.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
          }}
          onCloseAutoFocus={(event) => {
            event.preventDefault();
            if (!picked.current) returnTo.current?.focus();
            picked.current = false;
          }}
          className={cn(
            "fixed z-50 flex flex-col overflow-hidden bg-surface shadow-2xl focus:outline-none",
            phone
              ? "inset-0"
              : "left-1/2 top-[12vh] max-h-[min(560px,76vh)] w-[640px] max-w-[calc(100vw-2rem)] -translate-x-1/2 rounded-2xl border border-gray-200",
          )}
        >
          <Dialog.Title className="sr-only">Search</Dialog.Title>
          <PaletteBody
            sources={sources}
            phone={phone}
            onPick={(item) => {
              picked.current = true;
              setOpen(false);
              item.run();
            }}
          />
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

/** The box and its results; mounted while the search is open, so every opening starts empty. */
function PaletteBody({ sources, phone, onPick }: { sources: CommandSource[]; phone: boolean; onPick: (item: CommandItem) => void }) {
  const [text, setText] = useState("");
  const query = text.trim().toLowerCase();
  const groups = ordered(sources.flatMap((source) => source(query)));

  return (
    <Command label="Search" shouldFilter={false} loop className="flex min-h-0 flex-1 flex-col">
      <div className="flex items-center gap-2.5 border-b border-gray-200 pl-4 pr-3">
        <Search className="h-[18px] w-[18px] shrink-0 text-gray-500" aria-hidden="true" />
        {/* No autoFocus: it would take the focus before the dialog notes where it was. The dialog focuses this, its first
            field, itself. */}
        <Command.Input
          value={text}
          onValueChange={setText}
          placeholder="Search pages, settings, keys or values"
          className="h-14 min-w-0 flex-1 bg-transparent text-base text-gray-900 outline-none placeholder:text-gray-500"
        />
        {phone ? (
          <Dialog.Close className="h-11 px-1 text-[15px] font-medium text-link">Cancel</Dialog.Close>
        ) : (
          <kbd className="rounded border border-gray-200 px-1.5 text-[11px] text-gray-600">esc</kbd>
        )}
      </div>
      <Command.List
        label="Results"
        className={cn(
          "min-h-0 flex-1 overflow-y-auto overscroll-contain px-1.5 pb-2",
          "[&_[cmdk-group-heading]]:px-2.5 [&_[cmdk-group-heading]]:pb-1 [&_[cmdk-group-heading]]:pt-3 [&_[cmdk-group-heading]]:text-[11px] [&_[cmdk-group-heading]]:font-semibold [&_[cmdk-group-heading]]:uppercase [&_[cmdk-group-heading]]:tracking-wider [&_[cmdk-group-heading]]:text-gray-500",
        )}
      >
        <Command.Empty className="px-3 py-8 text-center text-sm text-gray-600">No match for “{text.trim()}”.</Command.Empty>
        {groups.map((group) => (
          <Command.Group key={group.heading} heading={group.heading}>
            {group.loading && (
              <Command.Loading label={`Loading ${group.heading.toLowerCase()}`} className="px-2.5 py-2 text-sm text-gray-600">
                Loading…
              </Command.Loading>
            )}
            {group.items.map((item) => (
              <Result key={item.id} item={item} query={query} phone={phone} onPick={onPick} />
            ))}
          </Command.Group>
        ))}
      </Command.List>
      {!phone && (
        <div className="flex flex-wrap gap-x-4 gap-y-1 border-t border-gray-200 px-4 py-2.5 text-xs text-gray-500">
          <span>↑↓ move</span>
          <span>↵ open</span>
          <span>esc close</span>
          <span className="ml-auto">Searches names, keys, values and help</span>
        </div>
      )}
    </Command>
  );
}

function Result({ item, query, phone, onPick }: { item: CommandItem; query: string; phone: boolean; onPick: (item: CommandItem) => void }) {
  const Icon = ICONS[item.icon];
  return (
    <Command.Item
      value={item.id}
      onSelect={() => onPick(item)}
      className={cn(
        "group flex cursor-pointer items-center gap-3 rounded-lg px-2.5 py-1.5 text-gray-900 data-[selected=true]:bg-accent-soft",
        phone ? "min-h-14" : "min-h-12",
      )}
    >
      <span className="grid h-7 w-7 shrink-0 place-items-center rounded-md bg-gray-100 text-gray-600">
        <Icon className="h-3.5 w-3.5" aria-hidden="true" />
      </span>
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span className="truncate text-sm font-medium">
          <Highlight text={item.title} query={query} />
        </span>
        {item.path && <span className="truncate text-xs text-gray-600">{item.path}</span>}
      </span>
      {item.value && <span className="min-w-0 max-w-[38%] shrink truncate rounded-md bg-gray-100 px-2 py-0.5 font-mono text-xs text-gray-700">{item.value}</span>}
      {!phone && <CornerDownLeft className="invisible h-3.5 w-3.5 shrink-0 text-gray-500 group-data-[selected=true]:visible" aria-hidden="true" />}
    </Command.Item>
  );
}

/** [text] with the first place it matches [query] in bold. */
function Highlight({ text, query }: { text: string; query: string }) {
  const at = query ? text.toLowerCase().indexOf(query) : -1;
  if (at < 0) return <>{text}</>;
  return (
    <>
      {text.slice(0, at)}
      <mark className="bg-transparent font-bold text-inherit">{text.slice(at, at + query.length)}</mark>
      {text.slice(at + query.length)}
    </>
  );
}

/** Each group's results best first, and the groups by their best result; a tie keeps the sources' order. */
function ordered(groups: CommandGroup[]): CommandGroup[] {
  const best = (group: CommandGroup) => Math.min(...group.items.map((item) => item.rank));
  return groups
    .filter((group) => group.items.length > 0 || group.loading)
    .map((group) => ({ ...group, items: [...group.items].sort((a, b) => a.rank - b.rank) }))
    .sort((a, b) => best(a) - best(b));
}
