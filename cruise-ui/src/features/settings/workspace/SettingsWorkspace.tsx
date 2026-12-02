import { useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { ChevronLeft, Search } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { shortcutLabel, useCommandPalette } from "@/shared/command/commands";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { useToast } from "@/shared/hooks/useToast";
import { useAppearance } from "@/shared/theme/appearance";
import { cn } from "@/shared/ui/utils";
import type { SettingLevel, SettingsView, SettingsViewEntry } from "../api";
import { hasConnectionTest, keyText } from "../fieldMeta";
import { useApplyToRunningOffer } from "@/features/delivery/task/settings/ApplyToRunningTasks";
import { useSaveSettings } from "../hooks";
import { OtherSettings } from "../OtherSettings";
import { ViewStatus } from "../ViewStatus";
import { fieldBlocked, relatedValues } from "../values";
import { ComplexValuePanel } from "./ComplexValuePanel";
import { LeaveGuardDialog } from "./LeaveGuardDialog";
import { SectionList, SectionSidebar, SectionTabs, type NavGroup, type NavSection } from "./SectionNav";
import { FROM_LIST, type ScopeLabels, type WorkspaceSection } from "./sections";
import { SettingsSection, type SectionFilter, type SectionRows } from "./SettingsSection";
import { UnsavedChangesBar } from "@/shared/ui/UnsavedChangesBar";
import { useLeaveGuard } from "./useLeaveGuard";
import { useSettingsDraft, type FieldState, type SettingsDraft } from "./useSettingsDraft";

/** What a page adds to one of its sections of settings: a connection's banner, a notice, a panel, a toolbar of its own… */
export interface SectionExtras {
  banner?: ReactNode;
  notice?: ReactNode;
  panel?: ReactNode;
  /** The section's own content in place of its settings; as a function, it places some of them among its own cards. */
  rows?: SectionRows;
  toolbar?: ReactNode;
  include?: (entry: SettingsViewEntry, state: FieldState) => boolean;
  cardOf?: (entry: SettingsViewEntry) => string;
  fold?: boolean;
  noteOf?: (entry: SettingsViewEntry) => ReactNode;
}

/**
 * Changes a page holds beside its settings — a form of a section saved through an endpoint of its own (a project's
 * Phases & skills): they are counted in the same bar, sent by the same Save changes after the settings, dropped by the same
 * Discard, and asked about before the page is left.
 */
export interface CompanionChanges {
  /** The section they are made in: its item in the navigation is marked while they wait. */
  section: string;
  /** One line per change for the bar ("Research: investigate added"); none while nothing is changed. */
  lines: string[];
  /**
   * How many times the person has changed them. A refusal stays in sight until the next one: the lines may change with no
   * edit at all, when what was refused is read again and a part of the change is gone.
   */
  edits: number;
  /** Sends them; it rejects with the server's refusal, and they stay for another try. */
  save: () => Promise<void>;
  /** Drops them: after Discard, and once they are saved and read back. */
  discard: () => void;
}

/** What a section's extras may use: the page's draft, and a way to bring one of its settings into view. */
export interface SectionContext {
  draft: SettingsDraft;
  focusField: (key: string) => void;
}

/** One settings page on the workspace: the project's, the organization's or the platform's. */
export interface SettingsPageConfig {
  level: SettingLevel;
  title: string;
  /** Above the title: where the page is ("Acme / Backend"). */
  crumb?: string;
  /** What the page edits; an organization's entries include the defaults it holds for its projects. */
  view: SettingsView | undefined;
  status: { error: unknown; retry: () => void; what: string };
  /** The view is on its way: a section of it the address names waits for it. */
  waiting: boolean;
  /** Every section, in the navigation's order; each names its group. */
  sections: WorkspaceSection[];
  groupNotes?: Record<string, string | undefined>;
  /** The section shown when the address names none. */
  fallback: string;
  /** A section to open when the address names none (a new project's Jira, an old `?tab=`). */
  startSection?: string;
  /** Sections the address may still name by an earlier id (`?section=claude`), each with the section it is now. */
  sectionAliases?: Record<string, string>;
  notice?: ReactNode;
  labels: ScopeLabels;
  /** The keys only an organization manager changes on this page: read-only, and said so. */
  orgManaged?: (entry: SettingsViewEntry) => boolean;
  /** What every field says when nothing on the page changes for this person (a demo account's page): all read-only. */
  readOnlyNote?: string;
  /** A section with no settings of its own (a form, the person's tokens): its content. */
  page?: (section: WorkspaceSection) => ReactNode;
  extras?: (section: WorkspaceSection, context: SectionContext) => SectionExtras;
  /** Changes of a form the page holds beside its settings, saved with them. */
  companion?: CompanionChanges;
}

/**
 * A settings page on the workspace — the project's, the organization's, the platform's: its sections in a list
 * beside the content on a desktop, in tabs on a tablet and as a list of their own on a phone (each section then opens on
 * its own screen); the section's address is `?section=`. Changes of every section wait together for Save changes, which
 * sends them in one request — and a form's beside them ([SettingsPageConfig.companion]) in one of its own after it;
 * leaving the page with any asks first. `&field=<key>` (the ⌘K search) opens the setting's
 * section, brings it into view, focuses it and flashes it.
 */
export function SettingsWorkspace({ config }: { config: SettingsPageConfig }) {
  const { view, sections, labels, waiting } = config;
  const mode = useShellMode();
  const phone = mode === "phone";
  const navigate = useNavigate();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const density = useAppearance((s) => s.density);
  const setDensity = useAppearance((s) => s.setDensity);
  const addToast = useToast((s) => s.add);
  const openSearch = useCommandPalette((s) => s.setOpen);

  const draft = useSettingsDraft(view, config.orgManaged, config.readOnlyNote);
  const companion = config.companion;
  const companionLines = companion?.lines ?? [];
  const [companionSaving, setCompanionSaving] = useState(false);
  // What the editors know of the other keys as the page stands: a value typed and not saved yet counts, so S3's fields open
  // as its keys are entered and S3 can be picked in the same Save changes, and the status pickers list the statuses of a
  // Jira project key just picked.
  const relatedNow = relatedValues(
    view?.entries ?? [],
    (entry) => {
      const state = draft.state(entry);
      if (state.resetPending) return entry.inherited?.hasValue ?? false;
      return state.dirty ? state.value.trim() !== "" : entry.hasValue;
    },
    (entry) => draft.state(entry).value,
  );
  const changesKey = JSON.stringify([draft.changes.map((item) => item.change), companion?.edits ?? 0]);
  const save = useSaveSettings();
  const applyOffer = useApplyToRunningOffer();
  // A refusal belongs to the changes it was given for: another edit hides it until the next Save changes.
  const [refusal, setRefusal] = useState<{ message: string; changes: string } | null>(null);
  const [filter, setFilter] = useState<SectionFilter>("all");
  // The value in the side panel; [opened]: the panel opened it with Override or Set, so Cancel closes it again.
  const [editingKey, setEditingKey] = useState<{ key: string; opened: boolean } | null>(null);
  const editing = view?.entries.find((entry) => entry.key === editingKey?.key) ?? null;
  const organization = view?.organization?.name ?? "the organization";

  // Each key's section on this page: a default for projects is in the organization's Defaults, not in a project's section.
  const sectionOfKey = useMemo(() => new Map(sections.flatMap((section) => section.entries.map((entry) => [entry.key, section.id] as const))), [sections]);

  // A setting the search picked: its section opens, and the setting is brought into view and flashed for a moment.
  const field = searchParams.get("field");
  const fieldEntry = field ? view?.entries.find((entry) => entry.key === field) : undefined;
  const fieldSection = fieldEntry ? sectionOfKey.get(fieldEntry.key) : undefined;
  const asked = searchParams.get("section");
  const requested = (asked ? (config.sectionAliases?.[asked] ?? asked) : null) ?? fieldSection ?? config.startSection ?? null;
  // Until the view arrives its sections are not known yet: a section the address names waits for it.
  const active = requested && (sections.some((s) => s.id === requested) || waiting) ? requested : config.fallback;
  const showList = phone && !requested;
  const current = sections.find((s) => s.id === active);

  const blocker = useLeaveGuard(draft.isDirty || companionLines.length > 0);

  // Another section starts at its top, its heading focused, as a new page would.
  const screen = `${active}:${showList}`;
  const shownScreen = useRef(screen);
  useEffect(() => {
    if (shownScreen.current === screen) return;
    shownScreen.current = screen;
    document.querySelector("main")?.scrollTo({ top: 0 });
    document.getElementById("settings-section-title")?.focus({ preventScroll: true });
  }, [screen]);

  // Each pick of the search is a navigation of its own (a key of its own), so picking the same setting again flashes it again.
  const pendingFocus = useRef<string | null>(null);
  const [flashEnded, setFlashEnded] = useState<string | null>(null);
  const jump = fieldEntry ? location.key : null;
  const flashing = jump && flashEnded !== jump ? field : null;
  useEffect(() => {
    if (!jump || !field) return;
    pendingFocus.current = field;
    const timer = setTimeout(() => setFlashEnded(jump), 2600);
    return () => clearTimeout(timer);
  }, [jump, field]);

  // A setting to bring into view (a pick of the search, a change Save changes refused, a default just added), once its
  // section shows it: centred, its control focused — or its Override when the control waits for one, or the row itself.
  useEffect(() => {
    const key = pendingFocus.current;
    if (!key) return;
    const row = document.getElementById(`field-${key}`);
    if (!row) return;
    pendingFocus.current = null;
    const still = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    row.scrollIntoView({ block: "center", behavior: still ? "auto" : "smooth" });
    const control = document.getElementById(`setting-${key}`) as HTMLButtonElement | HTMLInputElement | null;
    const target = control && !control.disabled ? control : (document.getElementById(`override-${key}`) ?? row);
    target.focus({ preventScroll: true });
  });
  // The row of a setting a section's own action shows (Add default) is on the page from the next render on.
  const focusField = (key: string) => {
    pendingFocus.current = key;
  };

  /**
   * Saves every change — the settings, then the form's beside them; false when one needs a fix (after [beforeJump], its
   * section opens) or the server refused them.
   */
  const saveAll = async (beforeJump?: () => void): Promise<boolean> => {
    if (!view) return false;
    const refuse = (message: string, changes = changesKey) => setRefusal({ message, changes });
    const failed = draft.validate();
    if (failed.length > 0) {
      refuse(failed.length === 1 ? `${keyText(failed[0]).label} needs a fix before saving.` : `${failed.length} settings need a fix before saving.`);
      beforeJump?.();
      const section = sectionOfKey.get(failed[0]);
      pendingFocus.current = failed[0];
      if (section && section !== active) navigate({ search: `?section=${section}` });
      return false;
    }
    const count = draft.count + companionLines.length;
    const savedModels = draft.changes.some((item) => item.change.key === "delivery.models-by-phase");
    if (draft.isDirty) {
      try {
        await save.mutateAsync({ level: config.level, changes: draft.changes.map((item) => item.change) });
      } catch (e) {
        refuse(apiErrorMessage(e, "Could not save the changes."));
        return false;
      }
      draft.discard();
    }
    if (companion && companionLines.length > 0) {
      setCompanionSaving(true);
      try {
        await companion.save();
      } catch (e) {
        const message = apiErrorMessage(e, "Could not save the changes.");
        // The settings are saved by now: what the refusal belongs to is the form's changes alone, until the next edit of them.
        refuse(message, JSON.stringify([[], companion.edits]));
        // Read again after a refusal, the form may hold less of the change than was sent, or none of it — and then no bar
        // is left to say why it is gone.
        addToast({ title: "Not saved", message, type: "error" });
        return false;
      } finally {
        setCompanionSaving(false);
      }
      companion.discard();
    }
    setRefusal(null);
    addToast({ title: "Settings saved", message: count === 1 ? "1 change saved." : `${count} changes saved.`, type: "success" });
    // Running tasks keep their own engine and model: ask whether this save should reach them (not after a platform save).
    if (savedModels && config.level !== "PLATFORM") void applyOffer.offer("delivery.models-by-phase", config.level);
    return true;
  };

  const discard = () => {
    draft.discard();
    companion?.discard();
    setRefusal(null);
  };

  const dirtySections = new Set(draft.changes.map((item) => sectionOfKey.get(item.change.key)));
  if (companion && companionLines.length > 0) dirtySections.add(companion.section);
  const navOf = (section: WorkspaceSection): NavSection => ({
    id: section.id,
    title: section.title,
    shortTitle: section.shortTitle,
    kind: section.kind,
    connected: section.connected,
    // A connection's dot follows its test where the page has one to run: the project's own use of it, or the organization's.
    // A read-only page (a demo account's) tests nothing: its dots follow the values.
    check:
      section.kind === "connection" && config.level !== "PLATFORM" && !config.readOnlyNote && hasConnectionTest(section.id.slice(2))
        ? { name: section.id.slice(2), level: config.level === "ORG" ? "ORG" : undefined }
        : undefined,
    right: section.right ?? (section.kind === "project" ? String(section.entries.length) : section.kind === "connection" && !section.connected ? (section.status ?? "Not set") : undefined),
    dirty: dirtySections.has(section.id),
    tone: section.tone,
  });
  const groups: NavGroup[] = [];
  for (const section of sections) {
    const last = groups[groups.length - 1];
    if (last && last.title === section.group) last.sections.push(navOf(section));
    else groups.push({ title: section.group, note: config.groupNotes?.[section.group], sections: [navOf(section)] });
  }

  const back = () => {
    if ((location.state as typeof FROM_LIST | null)?.fromSectionList) navigate(-1);
    else navigate({ search: "" }, { replace: true });
  };

  const content = (): ReactNode => {
    if (current && current.kind === "page") return config.page?.(current);
    if (!view || !current) return <ViewStatus error={config.status.error} retry={config.status.retry} what={config.status.what} />;
    if (current.kind === "other") return <OtherSettings rows={view.unknown} />;
    const extras = config.extras?.(current, { draft, focusField }) ?? {};
    return (
      <SettingsSection
        // A pick of the search starts the section afresh, so a setting under Advanced opens it.
        key={jump ? `${current.id}:${jump}` : current.id}
        section={current}
        reveal={fieldEntry && fieldSection === current.id ? fieldEntry.key : undefined}
        flash={flashing ?? undefined}
        draft={draft}
        organization={organization}
        labels={labels}
        compact={density === "compact" && !phone}
        touch={phone}
        filter={filter}
        onFilter={setFilter}
        density={density}
        onDensity={setDensity}
        // The row opens a locked value before it calls this; this render's draft still sees it locked.
        onEdit={(entry: SettingsViewEntry) => setEditingKey({ key: entry.key, opened: draft.state(entry).locked })}
        // A setting that has a value, or a change waiting, is never held: only an empty one waits for what comes first.
        blockedOf={(entry, state) => (entry.hasValue || state.dirty || state.overriding ? undefined : fieldBlocked(entry.key, relatedNow))}
        {...extras}
      />
    );
  };

  const lines = [...draft.changes.map((item) => item.line), ...companionLines];
  const saving = save.isPending || companionSaving;
  const saveError = refusal && refusal.changes === changesKey ? refusal.message : null;
  const bar = <UnsavedChangesBar lines={lines} saving={saving} error={saveError} touch={phone} onDiscard={discard} onSave={() => void saveAll()} />;
  const settingsCount = sections.reduce((count, section) => count + section.entries.length, 0);

  return (
    <div className="mx-auto w-full max-w-[1120px]">
      {showList || !phone ? (
        <div className="flex flex-wrap items-end justify-between gap-4">
          <div className="flex flex-col gap-1">
            {config.crumb && <div className="text-[13px] text-gray-500">{config.crumb}</div>}
            <h1 className="text-2xl font-bold tracking-tight text-gray-900">{config.title}</h1>
          </div>
          <button
            type="button"
            onClick={() => openSearch(true)}
            className={cn(
              "flex items-center gap-2.5 rounded-xl border border-gray-200 bg-surface pl-3 pr-2.5 text-left text-gray-500 hover:border-gray-300",
              phone ? "h-11 w-full text-[15px]" : "h-10 min-w-[220px] flex-[0_1_340px] text-sm",
            )}
          >
            <Search className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span className="min-w-0 flex-1 truncate">{settingsCount > 0 ? `Search ${settingsCount} settings, keys or values` : "Search settings"}</span>
            {!phone && <kbd className="rounded border border-gray-200 px-1.5 text-[11px] text-gray-600">{shortcutLabel()}</kbd>}
          </button>
        </div>
      ) : (
        <button type="button" onClick={back} className="-ml-2 inline-flex h-11 items-center gap-1 rounded-lg px-2 text-[15px] font-medium text-link">
          <ChevronLeft className="h-5 w-5" aria-hidden="true" />
          {config.title}
        </button>
      )}

      {config.notice && <div className="mt-4">{config.notice}</div>}

      {mode === "tablet" && <SectionTabs groups={groups} active={active} />}

      {showList ? (
        <div className="mt-5">
          <SectionList groups={groups} />
          {bar}
        </div>
      ) : (
        <div className="mt-6 flex items-start gap-8">
          {mode === "desktop" && <SectionSidebar groups={groups} active={active} />}
          <div className="min-w-0 max-w-[820px] flex-1">
            {content()}
            {bar}
          </div>
        </div>
      )}

      {view && (
        <ComplexValuePanel
          entry={editing}
          draft={draft}
          related={relatedNow}
          organization={organization}
          labels={labels}
          phone={phone}
          onClose={(applied) => {
            if (!applied && editing && editingKey?.opened) draft.cancelOpen(editing);
            setEditingKey(null);
          }}
        />
      )}
      {applyOffer.dialog}
      <LeaveGuardDialog
        open={blocker.state === "blocked"}
        lines={lines}
        saving={saving}
        phone={phone}
        onStay={() => blocker.reset?.()}
        onDiscard={() => {
          discard();
          blocker.proceed?.();
        }}
        onSave={() => {
          // A change that needs a fix closes the question first: its section then opens on this page.
          let jumped = false;
          void saveAll(() => {
            jumped = true;
            blocker.reset?.();
          }).then((saved) => {
            if (saved) blocker.proceed?.();
            else if (!jumped) blocker.reset?.();
          });
        }}
      />
    </div>
  );
}

/** A section with a form of its own (Agents, an organization's Profile): its heading over the form. */
export function OwnSectionView({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section aria-labelledby="settings-section-title" className="flex flex-col gap-4">
      <h2 id="settings-section-title" tabIndex={-1} className="text-xl font-semibold text-gray-900 outline-none">
        {title}
      </h2>
      {children}
    </section>
  );
}
