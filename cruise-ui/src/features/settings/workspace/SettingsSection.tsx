import { useState, type ReactNode } from "react";
import { ChevronRight, Rows2, Rows4 } from "lucide-react";
import type { Density } from "@/shared/theme/appearance";
import { cn } from "@/shared/ui/utils";
import type { SettingsViewEntry } from "../api";
import { keyText } from "../fieldMeta";
import { SettingField } from "./SettingField";
import { ADVANCED_KEYS, FIELD_GROUPS, GROUP_ORDER, type ScopeLabels, type WorkspaceSection } from "./sections";
import type { FieldState, SettingsDraft } from "./useSettingsDraft";

export type SectionFilter = "all" | "own";

/**
 * A section's own content in place of its settings: a node, or a function of the row of one of its settings by key
 * ([first]: the first row of its card, with no rule above it).
 */
export type SectionRows = ReactNode | ((field: (key: string, first?: boolean) => ReactNode) => ReactNode);

/**
 * A section of the workspace: its header with All / Set for the page's own and the density (or the page's own [toolbar]),
 * a [banner] (a connection's state with its test), any notice, the settings in cards (Advanced folded), then the section's
 * own panel (Jira fields, repositories). [rows] replaces the settings with a component of their own (the Claude
 * subscription, Notifications) — given as a function, it is handed the row of any of the section's settings to place among
 * its own cards. [reveal] is a setting the search picked: shown whatever the filter, Advanced open if it is there; [flash]
 * marks it for a moment. [include] keeps a setting out until it applies (a default not added yet), [cardOf] names its card
 * (the key's own card unless given), [fold] puts the rare ones under Advanced, [noteOf] writes a line under one.
 */
export function SettingsSection({
  section,
  draft,
  organization,
  labels,
  compact,
  touch,
  filter,
  onFilter,
  density,
  onDensity,
  onEdit,
  notice,
  panel,
  rows,
  reveal,
  flash,
  banner,
  toolbar,
  include,
  cardOf = (entry) => FIELD_GROUPS[entry.key] ?? "",
  fold = true,
  noteOf,
  blockedOf,
}: {
  section: WorkspaceSection;
  draft: SettingsDraft;
  organization: string;
  labels: ScopeLabels;
  compact: boolean;
  touch: boolean;
  filter: SectionFilter;
  onFilter: (filter: SectionFilter) => void;
  density: Density;
  onDensity: (density: Density) => void;
  onEdit: (entry: SettingsViewEntry) => void;
  notice?: ReactNode;
  panel?: ReactNode;
  rows?: SectionRows;
  reveal?: string;
  flash?: string;
  banner?: ReactNode;
  toolbar?: ReactNode;
  include?: (entry: SettingsViewEntry, state: FieldState) => boolean;
  cardOf?: (entry: SettingsViewEntry) => string;
  fold?: boolean;
  noteOf?: (entry: SettingsViewEntry) => ReactNode;
  /** Why a setting cannot be set yet, when another comes first; a setting with a value or a change of its own is never held. */
  blockedOf?: (entry: SettingsViewEntry, state: FieldState) => string | undefined;
}) {
  const folded = (entry: SettingsViewEntry) => fold && ADVANCED_KEYS.has(entry.key);
  const [advancedOpen, setAdvancedOpen] = useState(() => reveal !== undefined && fold && ADVANCED_KEYS.has(reveal));
  const states = new Map(section.entries.map((entry) => [entry.key, draft.state(entry)]));
  const entries = section.entries.filter((entry) => !include || include(entry, states.get(entry.key)!) || entry.key === reveal);
  const own = entries.filter((entry) => states.get(entry.key)!.own).length;
  const shown = entries.filter((entry) => filter === "all" || toolbar || entry.key === reveal || states.get(entry.key)!.own || states.get(entry.key)!.dirty);
  const main = shown.filter((entry) => !folded(entry));
  const advanced = shown.filter(folded);
  const groups = groupsOf(main, cardOf);
  // A change Save changes refused is never left folded away.
  const advancedShown = advancedOpen || advanced.some((entry) => states.get(entry.key)!.error);

  const field = (entry: SettingsViewEntry, first: boolean) => (
    <SettingField
      key={entry.key}
      entry={entry}
      state={states.get(entry.key)!}
      draft={draft}
      organization={organization}
      labels={labels}
      compact={compact}
      touch={touch}
      first={first}
      flash={entry.key === flash}
      note={noteOf?.(entry)}
      blocked={blockedOf?.(entry, states.get(entry.key)!)}
      onEdit={onEdit}
    />
  );

  const fieldOf = (key: string, first = true) => {
    const entry = section.entries.find((item) => item.key === key);
    return entry ? field(entry, first) : null;
  };
  const custom = typeof rows === "function" ? rows(fieldOf) : rows;

  return (
    <section aria-labelledby="settings-section-title" className="flex flex-col gap-[clamp(12px,calc(var(--row-py)*1.4),20px)]">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="flex min-w-0 flex-[1_1_300px] flex-col gap-1.5">
          <h2 id="settings-section-title" tabIndex={-1} className="text-xl font-semibold text-gray-900 outline-none">
            {section.title}
          </h2>
          {section.description && <p className="max-w-[560px] text-sm leading-relaxed text-gray-600">{section.description}</p>}
        </div>
        {!custom && (
          <div className={cn("flex flex-wrap items-center gap-2", touch && "w-full")}>
            {toolbar ?? (
              <Segmented
                label="Show settings"
                grow={touch}
                options={[
                  { id: "all", label: "All", count: entries.length },
                  { id: "own", label: labels.own, count: own },
                ]}
                value={filter}
                onChange={(id) => onFilter(id as SectionFilter)}
                touch={touch}
              />
            )}
            {!touch && (
              <Segmented
                label="Density"
                options={[
                  { id: "comfortable", label: "Comfortable", icon: <Rows2 className="h-3.5 w-3.5" aria-hidden="true" /> },
                  { id: "compact", label: "Compact", icon: <Rows4 className="h-3.5 w-3.5" aria-hidden="true" /> },
                ]}
                value={density}
                onChange={(id) => onDensity(id as Density)}
                touch={false}
              />
            )}
          </div>
        )}
      </div>

      {banner}

      {notice}

      {custom ?? (
        <>
          {shown.length === 0 && (
            <p className="text-sm text-gray-500">{toolbar ? "Nothing here yet." : `Nothing in this section is ${labels.own.charAt(0).toLowerCase()}${labels.own.slice(1)}.`}</p>
          )}
          {groups.map((group) => (
            <div key={group.title || "settings"} className="rounded-xl border border-gray-200 bg-surface">
              {group.title && <h3 className="px-[var(--row-px)] pb-1 pt-[clamp(10px,var(--row-py),16px)] text-[15px] font-semibold text-gray-900">{group.title}</h3>}
              {group.entries.map((entry, index) => field(entry, index === 0 && !group.title))}
            </div>
          ))}
          {advanced.length > 0 && (
            <div className="rounded-xl border border-gray-200 bg-surface">
              <button
                type="button"
                aria-expanded={advancedShown}
                onClick={() => setAdvancedOpen(!advancedShown)}
                className="flex w-full items-center gap-3 px-[var(--row-px)] py-[clamp(10px,var(--row-py),16px)] text-left"
              >
                <ChevronRight className={cn("h-4 w-4 shrink-0 text-gray-500 transition-transform", advancedShown && "rotate-90")} aria-hidden="true" />
                <span className="flex min-w-0 flex-col gap-0.5">
                  <span className="text-[15px] font-semibold text-gray-900">
                    Advanced <span className="font-medium text-gray-600">· {advanced.length === 1 ? "1 setting" : `${advanced.length} settings`}</span>
                  </span>
                  {!advancedShown && (
                    <span className="truncate text-[13px] text-gray-600">
                      {advanced
                        .slice(0, 4)
                        .map((entry) => keyText(entry.key).label)
                        .join(", ")}
                      {advanced.length > 4 && "…"}
                    </span>
                  )}
                </span>
              </button>
              {advancedShown && advanced.map((entry) => field(entry, false))}
            </div>
          )}
          {filter === "all" && panel}
        </>
      )}
    </section>
  );
}

/** The section's cards: an untitled one first for keys of no card, then the cards in their order (else their first key's). */
function groupsOf(entries: SettingsViewEntry[], cardOf: (entry: SettingsViewEntry) => string): { title: string; entries: SettingsViewEntry[] }[] {
  const groups = new Map<string, SettingsViewEntry[]>();
  for (const entry of entries) {
    const title = cardOf(entry);
    groups.set(title, [...(groups.get(title) ?? []), entry]);
  }
  const rank = (title: string) => {
    const at = GROUP_ORDER.indexOf(title);
    return at === -1 ? GROUP_ORDER.length : at;
  };
  return [...groups.entries()].sort(([a], [b]) => rank(a) - rank(b)).map(([title, list]) => ({ title, entries: list }));
}

export function Segmented({
  label,
  options,
  value,
  onChange,
  touch,
  grow = false,
}: {
  label: string;
  options: { id: string; label: string; count?: number; icon?: ReactNode }[];
  value: string;
  onChange: (id: string) => void;
  touch: boolean;
  grow?: boolean;
}) {
  return (
    <div role="group" aria-label={label} className={cn("flex gap-0.5 rounded-[9px] bg-gray-100 p-[3px]", grow && "flex-1")}>
      {options.map((option) => {
        const pressed = option.id === value;
        return (
          <button
            key={option.id}
            type="button"
            aria-pressed={pressed}
            onClick={() => onChange(option.id)}
            className={cn(
              "flex flex-1 items-center justify-center gap-1.5 whitespace-nowrap rounded-[7px] px-2.5 text-[13px]",
              touch ? "h-11" : "h-7",
              pressed ? "bg-surface font-semibold text-gray-900 shadow-sm ring-1 ring-control-border dark:bg-gray-300" : "font-medium text-gray-600 hover:text-gray-900",
            )}
          >
            {option.icon}
            {option.label}
            {option.count !== undefined && <span className="font-medium text-gray-500">{option.count}</span>}
          </button>
        );
      })}
    </div>
  );
}
