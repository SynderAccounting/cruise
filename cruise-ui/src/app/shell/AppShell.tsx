import { useEffect, useMemo, useRef, useState, type MouseEvent, type ReactNode } from "react";
import { NavLink, useLocation, useNavigate } from "react-router-dom";
import * as Dialog from "@radix-ui/react-dialog";
import { Menu, Search, X, type LucideIcon } from "lucide-react";
import { CommandPalette } from "@/shared/command/CommandPalette";
import { nameRank, shortcutLabel, useCommandPalette, type CommandSource } from "@/shared/command/commands";
import { useCommandShortcut } from "@/shared/command/useCommandShortcut";
import { CruiseLogo } from "@/shared/ui/CruiseLogo";
import { cn } from "@/shared/ui/utils";
import { useShellMode } from "@/shared/hooks/useShellMode";

export interface ShellNavItem {
  to: string;
  label: string;
  icon: LucideIcon;
  /** Active only on this exact address (a project's Dashboard), not on the pages under it. */
  end?: boolean;
}

export interface ShellNavGroup {
  heading?: string;
  items: ShellNavItem[];
}

/**
 * The frame every signed-in page sits in, in three forms by width: a 232 px sidebar from 1100 px, a 64 px icon
 * rail from 700 px and a top bar below that. Rail and top bar open the full sidebar as a drawer (focus kept inside, Esc and a
 * click outside close it, and so does going to another page). [header] sits under the logo (the project switcher),
 * [footer] at the bottom (the person, the theme, the version); [title] names the place in the phone's top bar. Every form
 * has a way into the ⌘K search, which finds the pages of [groups] and whatever [commands] add (the project's settings).
 */
export function AppShell({
  groups,
  header,
  footer,
  title,
  children,
  overlays,
  commands = [],
}: {
  groups: ShellNavGroup[];
  header?: ReactNode;
  footer?: ReactNode;
  title: string;
  children: ReactNode;
  overlays?: ReactNode;
  commands?: CommandSource[];
}) {
  const mode = useShellMode();
  const navigate = useNavigate();
  const openSearch = useCommandPalette((s) => s.setOpen);
  useCommandShortcut();
  // The shell's own pages come first in the search: going somewhere is what most searches are for.
  const pages = useMemo<CommandSource>(
    () => (query) => [
      {
        heading: "Pages",
        items: groups.flatMap((group) =>
          group.items.flatMap((item) => {
            const rank = query ? nameRank(item.label, query) - 1 : 0;
            if (rank < 0) return [];
            return [{ id: `page:${item.to}`, title: item.label, path: group.heading, icon: "page" as const, rank, run: () => navigate(item.to) }];
          }),
        ),
      },
    ],
    [groups, navigate],
  );
  const [drawerOpen, setDrawerOpen] = useState(false);
  // The ☰ that opened the drawer gets the focus back when it closes (Radix would look for a Dialog.Trigger).
  const opener = useRef<HTMLButtonElement | null>(null);
  const openDrawer = (event: MouseEvent<HTMLButtonElement>) => {
    opener.current = event.currentTarget;
    setDrawerOpen(true);
  };
  const { pathname } = useLocation();

  // A link followed from the drawer closes it, and so does widening the window to the full sidebar.
  useEffect(() => setDrawerOpen(false), [pathname, mode]);

  const sidebar = (
    <>
      <div className="px-3 pt-5 pb-4 border-b border-gray-200">
        <div className="px-2">
          <CruiseLogo />
        </div>
        {header && <div className="mt-4">{header}</div>}
        <button
          type="button"
          onClick={() => {
            setDrawerOpen(false);
            openSearch(true);
          }}
          className="mt-3 flex h-9 w-full items-center gap-2 rounded-lg border border-gray-200 bg-surface px-2.5 text-left text-sm text-gray-500 hover:border-gray-300"
        >
          <Search className="h-4 w-4 shrink-0" aria-hidden="true" />
          <span className="flex-1">Search</span>
          <kbd className="rounded border border-gray-200 px-1.5 text-[11px] text-gray-600">{shortcutLabel()}</kbd>
        </button>
      </div>
      <nav aria-label="Main" className="flex-1 p-3 space-y-0.5">
        {groups.map((group, index) => (
          <div key={group.heading ?? index} className={cn(index > 0 && "pt-4")}>
            {group.heading && (
              <div className="px-3 pb-1.5 text-[11px] font-semibold uppercase tracking-wider text-gray-500">{group.heading}</div>
            )}
            {group.items.map((item) => (
              <SidebarLink key={item.to} item={item} />
            ))}
          </div>
        ))}
      </nav>
      {footer && <div className="p-4 border-t border-gray-200">{footer}</div>}
    </>
  );

  return (
    <div className="flex h-dvh flex-col bg-gray-50 tablet:flex-row">
      {mode === "desktop" && (
        // Scrolls on its own in a window shorter than its links: overflowing, it would make the whole page scroll.
        <aside className="flex w-[232px] shrink-0 flex-col overflow-y-auto border-r border-gray-200 bg-surface">{sidebar}</aside>
      )}

      {mode === "tablet" && (
        <nav aria-label="Main" className="flex w-16 shrink-0 flex-col items-center gap-1 overflow-y-auto border-r border-gray-200 bg-surface py-4">
          <MenuButton onClick={openDrawer} />
          <SearchButton onClick={() => openSearch(true)} />
          <div className="my-2 h-px w-7 bg-gray-200" />
          {groups.map((group, index) => (
            <div key={group.heading ?? index} className="flex flex-col items-center gap-1">
              {index > 0 && <div className="my-2 h-px w-7 bg-gray-200" />}
              {group.items.map((item) => (
                <RailLink key={item.to} item={item} />
              ))}
            </div>
          ))}
        </nav>
      )}

      {mode === "phone" && (
        <header className="flex h-14 shrink-0 items-center gap-1 border-b border-gray-200 bg-surface px-1.5">
          <MenuButton onClick={openDrawer} />
          <span className="min-w-0 flex-1 truncate text-[17px] font-semibold text-gray-900">{title}</span>
          <SearchButton onClick={() => openSearch(true)} />
        </header>
      )}

      {/* relative: an absolutely positioned element inside (an sr-only label, say) belongs to this scroll box. Without
          it, its box is the page's: it stays put while the content scrolls, and one lower than the window makes the
          whole page scroll past this full-height layout, a white band under it. */}
      <main className="relative min-h-0 min-w-0 flex-1 overflow-auto p-4 tablet:p-6 desktop:p-8">{children}</main>

      {mode !== "desktop" && (
        <Dialog.Root open={drawerOpen} onOpenChange={setDrawerOpen}>
          <Dialog.Portal>
            <Dialog.Overlay className="fixed inset-0 z-40 bg-black/40 dark:bg-black/70" />
            <Dialog.Content
              onCloseAutoFocus={(event) => {
                event.preventDefault();
                opener.current?.focus();
              }}
              className="fixed inset-y-0 left-0 z-50 flex w-[300px] max-w-[85vw] flex-col overflow-y-auto bg-surface shadow-xl focus:outline-none"
            >
              <Dialog.Title className="sr-only">Menu</Dialog.Title>
              <Dialog.Description className="sr-only">The portal's pages, your account and the theme.</Dialog.Description>
              <Dialog.Close
                aria-label="Close menu"
                className="absolute right-2 top-3 grid h-11 w-11 place-items-center rounded-lg text-gray-600 hover:bg-gray-100 hover:text-gray-900"
              >
                <X className="h-5 w-5" aria-hidden="true" />
              </Dialog.Close>
              {sidebar}
            </Dialog.Content>
          </Dialog.Portal>
        </Dialog.Root>
      )}

      <CommandPalette sources={[pages, ...commands]} />
      {overlays}
    </div>
  );
}

function SearchButton({ onClick }: { onClick: () => void }) {
  return (
    <button
      type="button"
      aria-label={`Search (${shortcutLabel()})`}
      title={`Search (${shortcutLabel()})`}
      onClick={onClick}
      className="grid h-11 w-11 shrink-0 place-items-center rounded-lg text-gray-700 hover:bg-gray-100 hover:text-gray-900"
    >
      <Search className="h-5 w-5" aria-hidden="true" />
    </button>
  );
}

function MenuButton({ onClick }: { onClick: (event: MouseEvent<HTMLButtonElement>) => void }) {
  return (
    <button
      type="button"
      aria-label="Open menu"
      onClick={onClick}
      className="grid h-11 w-11 shrink-0 place-items-center rounded-lg text-gray-700 hover:bg-gray-100 hover:text-gray-900"
    >
      <Menu className="h-5 w-5" aria-hidden="true" />
    </button>
  );
}

function SidebarLink({ item }: { item: ShellNavItem }) {
  const Icon = item.icon;
  return (
    <NavLink
      to={item.to}
      end={item.end}
      className={({ isActive }) =>
        cn(
          "flex h-10 items-center gap-3 rounded-lg px-3 text-sm transition-colors",
          isActive ? "bg-gray-100 font-semibold text-gray-900" : "font-medium text-gray-600 hover:bg-gray-100 hover:text-gray-900",
        )
      }
    >
      <Icon className="h-4 w-4 shrink-0" aria-hidden="true" />
      <span className="truncate">{item.label}</span>
    </NavLink>
  );
}

function RailLink({ item }: { item: ShellNavItem }) {
  const Icon = item.icon;
  return (
    <NavLink
      to={item.to}
      end={item.end}
      aria-label={item.label}
      title={item.label}
      className={({ isActive }) =>
        cn(
          "grid h-11 w-11 place-items-center rounded-lg transition-colors",
          isActive ? "bg-gray-100 text-gray-900" : "text-gray-600 hover:bg-gray-100 hover:text-gray-900",
        )
      }
    >
      <Icon className="h-5 w-5" aria-hidden="true" />
    </NavLink>
  );
}
