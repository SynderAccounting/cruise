import { useEffect, useRef } from "react";
import { Link } from "react-router-dom";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { ChevronDown, ChevronRight } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { useConnectionCheck } from "../hooks";
import { FROM_LIST, type SectionKind } from "./sections";

export interface NavSection {
  id: string;
  title: string;
  shortTitle: string;
  kind: SectionKind;
  /** On the right of the item: the number of settings, "off", or "Not set" for a connection. */
  right?: string;
  connected?: boolean;
  /**
   * A connection with a test, on a page that tests it — as the open project uses it, or (`ORG`) as the organization has it
   * set: its dot follows the check, not the saved values.
   */
  check?: { name: string; level?: "ORG" };
  /** A change of this section waits for Save changes. */
  dirty: boolean;
  tone?: "danger";
}

export interface NavGroup {
  /** "" for a group listed apart, with no heading (Danger zone). */
  title: string;
  note?: string;
  sections: NavSection[];
}

/** A section's address: the settings page with `?section=` — a link that opens it, and Back that returns. */
const to = (id: string) => ({ search: `?section=${id}` });

/**
 * Whether [section]'s connection works now: `down` once its check said no, `checking` while it is asked, else by its
 * values — set or not. The check is the card's own ([useConnectionCheck]): asked once for both, when every value is set.
 */
function useConnectionTone(section: NavSection): "ok" | "down" | "checking" | "off" {
  const check = useConnectionCheck(section.check?.name ?? "", section.check?.level, !!section.check && !!section.connected);
  if (!section.check || !section.connected) return section.connected ? "ok" : "off";
  if (check.data) return check.data.status === "UP" ? "ok" : "down";
  if (check.isFetching) return "checking";
  // The check itself was refused, or has not been asked: nothing is known beyond the values.
  return "off";
}

function Dot({ section }: { section: NavSection }) {
  const tone = useConnectionTone(section);
  if (section.kind !== "connection") return null;
  return (
    <span
      aria-hidden="true"
      className={cn(
        "h-2 w-2 shrink-0 rounded-full border-[1.5px]",
        tone === "ok" ? "border-green-600 bg-green-600" : tone === "down" ? "border-red-600 bg-red-600" : "border-gray-400 bg-transparent",
        tone === "checking" && "animate-pulse",
      )}
    />
  );
}

/** On the right of an item: what its section says of itself — or, for a connection whose check failed, that it is not working. */
function Right({ section, className }: { section: NavSection; className: string }) {
  const tone = useConnectionTone(section);
  if (tone === "down") return <span className={cn(className, "text-red-700")}>Not working</span>;
  if (!section.right) return null;
  return <span className={cn(className, "text-gray-500")}>{section.right}</span>;
}

function Changed({ section }: { section: NavSection }) {
  if (!section.dirty) return null;
  return <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500" aria-label="Unsaved changes" />;
}

/**
 * The desktop's section list beside the content: sticky, scrolling on its own when it is taller than the window — short
 * enough to end inside the window before the page scrolls too (the header above it takes about 8rem).
 */
export function SectionSidebar({ groups, active }: { groups: NavGroup[]; active: string }) {
  return (
    <nav aria-label="Settings sections" className="sticky top-0 max-h-[calc(100dvh-8rem)] w-[236px] shrink-0 overflow-y-auto pb-6">
      {groups.map((group, index) => (
        <div key={`${index}:${group.title}`} className={cn(index > 0 && "pt-5")}>
          {group.title && (
            <div className="flex items-baseline justify-between px-2.5 pb-1.5 text-[11px] font-semibold uppercase tracking-wider text-gray-500">
              <span>{group.title}</span>
              {group.note && <span className="text-xs font-medium normal-case tracking-normal">{group.note}</span>}
            </div>
          )}
          {group.sections.map((section) => {
            const current = section.id === active;
            return (
              <Link
                key={section.id}
                to={to(section.id)}
                aria-current={current ? "page" : undefined}
                className={cn(
                  "flex h-8 items-center gap-2.5 rounded-lg px-2.5 text-sm",
                  current
                    ? "bg-surface font-semibold text-gray-900 shadow-sm ring-1 ring-gray-200"
                    : section.tone === "danger"
                      ? "text-red-700 hover:bg-red-50"
                      : "text-gray-700 hover:bg-gray-100",
                )}
              >
                <Dot section={section} />
                <span className="truncate">{section.title}</span>
                <Changed section={section} />
                <Right section={section} className="ml-auto text-xs font-normal" />
              </Link>
            );
          })}
        </div>
      ))}
    </nav>
  );
}

/** The tablet's tabs of the project's sections, with every section behind All sections. */
export function SectionTabs({ groups, active }: { groups: NavGroup[]; active: string }) {
  // The biggest group gets the tabs (the project's sections, the connections, the server's); the rest are behind the menu.
  const tabs = groups.reduce<NavSection[]>((most, group) => (group.sections.length > most.length ? group.sections : most), []);
  // A section with no tab (a connection, one of the person's own) is named on the menu's button instead.
  const outside = tabs.some((section) => section.id === active) ? undefined : groups.flatMap((group) => group.sections).find((section) => section.id === active);
  // The open section's tab is scrolled into the strip (a search can open the last one). By the strip's own scroll, not
  // scrollIntoView: that would also scroll the page, away from the setting the search brought into view.
  const strip = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const list = strip.current;
    const tab = list?.querySelector<HTMLElement>('[aria-selected="true"]');
    if (!list || !tab) return;
    if (tab.offsetLeft < list.scrollLeft || tab.offsetLeft + tab.offsetWidth > list.scrollLeft + list.clientWidth - 40)
      list.scrollLeft = tab.offsetLeft - 16;
    // The tabs of a page whose view is still on its way come later than the section's address.
  }, [active, tabs.length]);
  return (
    <div className="mt-4 flex items-center gap-2 border-b border-gray-200">
      <div className="relative min-w-0 flex-1">
        <div ref={strip} role="tablist" aria-label="Settings sections" className="relative flex gap-0.5 overflow-x-auto pr-10 [scrollbar-width:none]">
          {tabs.map((section) => {
            const current = section.id === active;
            return (
              <Link
                key={section.id}
                role="tab"
                aria-selected={current}
                to={to(section.id)}
                className={cn(
                  "flex h-11 shrink-0 items-center gap-1.5 border-b-2 px-3 text-sm",
                  current ? "border-gray-900 font-semibold text-gray-900" : "border-transparent font-medium text-gray-600 hover:text-gray-900",
                )}
              >
                {section.shortTitle}
                <Changed section={section} />
              </Link>
            );
          })}
        </div>
        <span aria-hidden="true" className="pointer-events-none absolute inset-y-0 right-0 w-12 bg-gradient-to-r from-transparent to-gray-50" />
      </div>
      <DropdownMenu.Root>
        <DropdownMenu.Trigger
          aria-label={outside ? `All sections, now ${outside.title}` : undefined}
          className={cn(
            "mb-1 flex h-9 max-w-56 shrink-0 items-center gap-1.5 rounded-lg border bg-surface px-3 text-[13px]",
            outside ? "border-gray-900 font-semibold text-gray-900" : "border-gray-200 font-medium text-gray-800",
          )}
        >
          <span className="truncate">{outside?.title ?? "All sections"}</span>
          <ChevronDown className="h-3.5 w-3.5" aria-hidden="true" />
        </DropdownMenu.Trigger>
        <DropdownMenu.Portal>
          <DropdownMenu.Content align="end" sideOffset={6} collisionPadding={8} className="z-50 max-h-[70dvh] w-72 overflow-y-auto rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg">
            {groups.map((group, index) => (
              <DropdownMenu.Group key={`${index}:${group.title}`}>
                {group.title ? (
                  <DropdownMenu.Label className="px-2.5 pb-1 pt-2.5 text-[11px] font-semibold uppercase tracking-wider text-gray-500">{group.title}</DropdownMenu.Label>
                ) : (
                  <DropdownMenu.Separator className="my-1.5 h-px bg-gray-200" />
                )}
                {group.sections.map((section) => (
                  <DropdownMenu.Item key={section.id} asChild>
                    <Link
                      to={to(section.id)}
                      className={cn(
                        "flex h-10 items-center gap-2.5 rounded-md px-2.5 text-sm outline-none data-[highlighted]:bg-gray-100",
                        section.id === active ? "font-semibold text-gray-900" : section.tone === "danger" ? "text-red-700" : "text-gray-700",
                      )}
                    >
                      <Dot section={section} />
                      {section.title}
                      <Changed section={section} />
                      <Right section={section} className="ml-auto text-xs" />
                    </Link>
                  </DropdownMenu.Item>
                ))}
              </DropdownMenu.Group>
            ))}
          </DropdownMenu.Content>
        </DropdownMenu.Portal>
      </DropdownMenu.Root>
    </div>
  );
}

/** The phone's first screen: every section in its group; a section opens on a screen of its own. */
export function SectionList({ groups }: { groups: NavGroup[] }) {
  return (
    <div className="flex flex-col gap-5">
      {groups.map((group, index) => (
        <div key={`${index}:${group.title}`} className="flex flex-col gap-2">
          {group.title && (
            <div className="flex justify-between px-1 text-xs font-semibold uppercase tracking-wider text-gray-500">
              <span>{group.title}</span>
              {group.note && <span className="font-medium normal-case tracking-normal">{group.note}</span>}
            </div>
          )}
          <div className="overflow-hidden rounded-2xl border border-gray-200 bg-surface">
            {group.sections.map((section, index) => (
              <Link
                key={section.id}
                to={to(section.id)}
                state={FROM_LIST}
                className={cn("flex min-h-12 items-center gap-3 px-4 text-[15px]", section.tone === "danger" ? "text-red-700" : "text-gray-900", index > 0 && "border-t border-gray-100")}
              >
                <Dot section={section} />
                <span className="min-w-0 flex-1 truncate">{section.title}</span>
                {section.dirty && <span className="text-[13px] font-medium text-changed">Unsaved</span>}
                <Right section={section} className="text-sm" />
                <ChevronRight className="h-4 w-4 shrink-0 text-gray-400" aria-hidden="true" />
              </Link>
            ))}
          </div>
        </div>
      ))}
    </div>
  );
}
