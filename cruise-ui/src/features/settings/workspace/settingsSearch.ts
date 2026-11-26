import { nameRank, type CommandGroup, type CommandItem } from "@/shared/command/commands";
import type { SettingsViewEntry } from "../api";
import { builtInDefault, keyText } from "../fieldMeta";
import { isOn, msToMin, parseJson } from "../values";
import { ADVANCED_KEYS, FIELD_GROUPS, SUMMARY_NOUNS, type WorkspaceSection } from "./sections";

/** At most this many settings in the results: past it the query wants another word. */
const MAX_SETTINGS = 40;

/** A settings page in the search: its sections, how to open one of them (and one setting), and the groups' headings. */
export interface SettingsSearchPage {
  sections: WorkspaceSection[];
  /** Its settings are on their way (the page's view is read when the search opens). */
  loading: boolean;
  /** Opens the page at a search of `section=…` or `section=…&field=…`. */
  go: (search: string) => void;
  sectionsHeading: string;
  settingsHeading: string;
  /** A setting it lists; every one of its sections' unless given (an organization's defaults it does not hold are not). */
  listed?: (entry: SettingsViewEntry, section: WorkspaceSection) => boolean;
}

/**
 * A settings page in the ⌘K search: its sections by name, and — once something is typed — every setting of its sections by
 * its name (from the start better than inside), its key, its value or its help, in that order.
 */
export function settingsCommandGroups(query: string, page: SettingsSearchPage): CommandGroup[] {
  const { sections, go } = page;
  const sectionItems: CommandItem[] = sections.flatMap((section) => {
    const rank = query ? nameRank(section.title, query) - 1 : 0;
    if (rank < 0) return [];
    const count = section.entries.length;
    const value =
      section.right ??
      (section.kind === "connection" && !section.connected ? "Not set" : count > 0 ? `${count} ${count === 1 ? "setting" : "settings"}` : undefined);
    return [{ id: `${page.settingsHeading}:section:${section.id}`, title: section.title, path: section.group || undefined, value, icon: "section" as const, rank, run: () => go(`section=${section.id}`) }];
  });
  const groups: CommandGroup[] = [{ heading: page.sectionsHeading, items: sectionItems }];
  if (!query) return groups;

  if (page.loading) return [...groups, { heading: page.settingsHeading, items: [], loading: true }];
  const settings: CommandItem[] = [];
  for (const section of sections) {
    if (section.kind !== "project" && section.kind !== "connection") continue;
    for (const entry of section.entries) {
      if (page.listed && !page.listed(entry, section)) continue;
      const text = keyText(entry.key);
      const help = [typeof text.help === "string" ? text.help : "", entry.description ?? ""].join(" ");
      const label = nameRank(text.label, query);
      const rank =
        label > 0
          ? label
          : entry.key.toLowerCase().includes(query)
            ? 3
            : !entry.encrypted && (entry.value ?? "").toLowerCase().includes(query)
              ? 4
              : help.toLowerCase().includes(query) || section.title.toLowerCase().includes(query)
                ? 5
                : -1;
      if (rank < 0) continue;
      const card = FIELD_GROUPS[entry.key] ?? (ADVANCED_KEYS.has(entry.key) ? "Advanced" : "");
      settings.push({
        // Each page's results are its own: the same key can be a project's setting and an organization's default.
        id: `${page.settingsHeading}:setting:${entry.key}`,
        title: text.label,
        path: [section.group, section.title, card].filter(Boolean).join(" › "),
        value: valueText(entry),
        icon: "setting",
        rank,
        run: () => go(`section=${section.id}&field=${encodeURIComponent(entry.key)}`),
      });
    }
  }
  settings.sort((a, b) => a.rank - b.rank);
  return [...groups, { heading: page.settingsHeading, items: settings.slice(0, MAX_SETTINGS) }];
}

/** A setting's value in a result: On/Off, a choice's label, minutes, how many entries a map holds, Set for a secret. */
function valueText(entry: SettingsViewEntry): string | undefined {
  if (entry.encrypted) return entry.hasValue ? "Set" : "Not set";
  if (entry.editor === "TOGGLE") return isOn(entry.value, builtInDefault(entry.key) === "true") ? "On" : "Off";
  const value = entry.value ?? builtInDefault(entry.key) ?? "";
  if (value === "") return undefined;
  if (entry.editor === "MINUTES_FROM_MS") return `${msToMin(value)} min`;
  const choice = keyText(entry.key).choices?.find((c) => c.value === value);
  if (choice) return choice.label;
  const parsed = entry.editor === "JSON" || entry.editor.startsWith("CUSTOM:") || entry.editor === "MULTISELECT" ? parseJson(value) : undefined;
  if (Array.isArray(parsed) && parsed.every((item) => typeof item === "string")) return parsed.length === 0 ? "None" : clip(parsed.join(", "));
  if (parsed && typeof parsed === "object") {
    const count = Array.isArray(parsed) ? parsed.length : Object.keys(parsed).length;
    const [one, many] = SUMMARY_NOUNS[entry.key] ?? ["entry", "entries"];
    return count === 0 ? "None" : `${count} ${count === 1 ? one : many}`;
  }
  return clip(value);
}

function clip(text: string): string {
  return text.length > 30 ? `${text.slice(0, 29)}…` : text;
}
