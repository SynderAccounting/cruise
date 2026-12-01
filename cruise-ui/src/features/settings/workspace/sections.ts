import type { SettingsView, SettingsViewEntry } from "../api";
import { AI_ENGINES_INTEGRATION, builtInDefault, connectionOf, keyText, sectionTitle } from "../fieldMeta";
import { DOC_STORAGE_TARGETS, S3_TARGET, parseJson, relatedValues } from "../values";

/**
 * How the settings workspace lays its pages out — the project's, the organization's and the platform's: their
 * sections, each section's cards, and what goes under Advanced. The words are the page's; the keys and their values stay
 * the server's.
 */

/** A section of settings (`project`: a page's own keys), a connection, a form of its own (`page`), or Other settings. */
export type SectionKind = "project" | "connection" | "page" | "other";

export interface WorkspaceSection {
  /**
   * `p-<section>` for a project's keys, `c-<section>` for an organization's connections, `s-<section>` for the server's,
   * `y-…` for the person's own, a plain word for a form of its own (`profile`, `defaults`).
   */
  id: string;
  kind: SectionKind;
  /** The navigation's group it is listed under ("Project", "Connections", …); "" for one listed apart (Danger zone). */
  group: string;
  title: string;
  /** The tablet's tab label. */
  shortTitle: string;
  description: string;
  entries: SettingsViewEntry[];
  /** A connection's state: connected once one of its secrets is set, or when it has none to set. */
  connected?: boolean;
  /** What its banner says in place of Connected or Not set: Files says where documents are kept. */
  status?: string;
  /** On the right of its item in the navigation, in place of its number of settings. */
  right?: string;
  tone?: "danger";
}

/** How a page names its own values and their actions: "Set for Backend", "Set on this server", "Remove default"… */
export interface ScopeLabels {
  /** Whose values the page sets: "Backend", "Acme", "this server". */
  name: string;
  /** The action that opens a value of someone else's (a built-in default) for one of the page's own. */
  set: string;
  /** The filter's option of the page's own values. */
  own: string;
  /** The ⋯ menu's action dropping the page's own value of an organization's, and the badge while it waits. */
  reset: (organization: string) => string;
  resetBadge: (organization: string) => string;
  /** Its organization's keys lead to Organization settings (the project page's ⋯). */
  orgLink: boolean;
}

export function projectLabels(project: string): ScopeLabels {
  return {
    name: project,
    set: `Set for ${project}`,
    own: `Set for ${project}`,
    reset: (organization) => `Reset to ${organization}`,
    resetBadge: (organization) => `reset to ${organization}`,
    orgLink: true,
  };
}

export function orgLabels(organization: string): ScopeLabels {
  return {
    name: organization,
    set: `Set for ${organization}`,
    own: `Set for ${organization}`,
    reset: () => "Remove default",
    resetBadge: () => "default removed",
    orgLink: false,
  };
}

export const PLATFORM_LABELS: ScopeLabels = {
  name: "this server",
  set: "Set on this server",
  own: "Set on this server",
  reset: () => "Reset",
  resetBadge: () => "reset",
  orgLink: false,
};

/** Connect with Atlassian's row of a Jira connection: shown as the connection's state, never as a key to edit. */
export const JIRA_OAUTH = "JIRA_OAUTH";

/**
 * Who sees which part of the page: the project's own settings and Prompts are a manager's or its Project Manager's or
 * Lead's; what is the organization's alone (its subscription and engine keys, its QA, its settings page) an organization
 * manager's.
 */
export interface SettingsAccess {
  canManage: boolean;
  canManageOrg: boolean;
  canSeePrompts: boolean;
  canSeeAgents: boolean;
  /** Reads the project's settings: whoever changes them, and a demo account, which only looks. */
  canSeeSettings: boolean;
  /** Why nothing on the page changes for this person — a demo account's reason — or null. */
  readOnly: string | null;
}

/** The navigation's (and the search's) group of each kind of section. */
export const GROUP_LABELS: Record<SectionKind, string> = { project: "Project", other: "Project", connection: "Connections", page: "" };

export const OTHER_SECTION = "o-other";

function pageSection(id: string, title: string, kind: SectionKind, group = GROUP_LABELS[kind], extra: Partial<WorkspaceSection> = {}): WorkspaceSection {
  return { id, kind, group, title, shortTitle: title, description: "", entries: [], ...extra };
}

/**
 * The project's own pages listed with its sections, as [access] lets them be seen: the agents that run its phases and the
 * prompts its sessions are given — the project's both, not the person's. Their ids are kept from when they were (`y-`).
 */
export function projectPages(access: SettingsAccess): WorkspaceSection[] {
  return [
    ...(access.canSeeAgents ? [pageSection("y-agents", "Agents", "page", GROUP_LABELS.project)] : []),
    ...(access.canSeePrompts ? [pageSection("y-prompts", "Prompts", "page", GROUP_LABELS.project)] : []),
  ];
}

/** The six values the Test Server connection needs before Start QA can deploy through it. */
const TEST_SERVER_NEEDS = [
  "TEST_SERVER_BASE_URL",
  "TEST_SERVER_EMAIL",
  "TEST_SERVER_PASSWORD",
  "TEST_SERVER_STATUS_PATH",
  "TEST_SERVER_START_PATH",
  "TEST_SERVER_NUMBER_FIELD",
];

/**
 * The Test Server connection works only with every one of its six values: until then Start QA deploys nothing through it.
 * So a card that holds some of them says what is still missing instead of Connected.
 */
function testServerState(entries: SettingsViewEntry[]): Pick<WorkspaceSection, "connected" | "status"> {
  const missing = TEST_SERVER_NEEDS.filter((key) => !entries.some((entry) => entry.key === key && entry.hasValue));
  if (missing.length === 0) return { connected: true };
  if (missing.length === TEST_SERVER_NEEDS.length) return { connected: false };
  return { connected: false, status: missing.length === 1 ? `${keyText(missing[0]).label} is not set` : `${missing.length} values are not set` };
}

/**
 * Files needs nothing connected to work: with nothing chosen, documents are kept in the portal's own folder. So it says
 * where they are kept, and is unset only while S3 is chosen and S3's settings are not all there.
 */
function filesState(entries: SettingsViewEntry[]): Pick<WorkspaceSection, "connected" | "status"> {
  const stored = entries.find((entry) => entry.key === DOC_STORAGE_TARGETS)?.value ?? builtInDefault(DOC_STORAGE_TARGETS) ?? "[]";
  const parsed = parseJson(stored);
  const picked = Array.isArray(parsed) ? parsed.map(String) : [];
  const chosen = picked.length > 0 ? picked : ["LOCAL"];
  if (chosen.includes(S3_TARGET) && relatedValues(entries).s3Missing.length > 0) return { connected: false, status: "S3 is not set up" };
  const labels = keyText(DOC_STORAGE_TARGETS).options ?? [];
  return { connected: true, status: chosen.map((value) => labels.find((option) => option.value === value)?.label ?? value).join(", ") };
}

/** "Other settings": the page level's rows no key explains, when there are any. */
export function otherSection(view: SettingsView | undefined, group = GROUP_LABELS.other): WorkspaceSection | null {
  return view && view.unknown.length > 0 ? pageSection(OTHER_SECTION, "Other settings", "other", group) : null;
}

/** Every section of the page in the navigation's order: the project's with its pages in [SECTION_ORDER], Other settings, the connections. */
export function workspaceSections(view: SettingsView | undefined, access: SettingsAccess): WorkspaceSection[] {
  const sections = view ? settingSections(view) : [];
  const other = otherSection(view);
  // Array.sort is stable: a section the order does not name keeps its place after the named ones.
  const project = [...sections.filter((s) => s.kind === "project"), ...projectPages(access)].sort((a, b) => rankOf(a.id) - rankOf(b.id));
  return [...project, ...(other ? [other] : []), ...sections.filter((s) => s.kind === "connection")];
}

/** The project's QA section: where its QA switch is, and — while the project has QA — its QA settings. */
export const PROJECT_QA_SECTION = "p-qa";

/**
 * [sections] with the project's QA section in its place even while the project has no QA and so no QA setting to show:
 * the switch that gives it QA lives there, so the section cannot go with the settings it brings.
 */
export function withProjectQaSection(sections: WorkspaceSection[]): WorkspaceSection[] {
  if (sections.some((s) => s.id === PROJECT_QA_SECTION) || !sections.some((s) => s.kind === "project")) return sections;
  // A page of its own, listed with the project's sections: it has no setting to list, only the switch.
  const section = pageSection(PROJECT_QA_SECTION, "QA", "page", GROUP_LABELS.project);
  const before = sections.findIndex((s) => (s.kind !== "project" && s.group !== GROUP_LABELS.project) || rankOf(s.id) > rankOf(PROJECT_QA_SECTION));
  return before === -1 ? [...sections, section] : [...sections.slice(0, before), section, ...sections.slice(before)];
}

/** A section opened from the phone's list: its Back goes back in history rather than adding the list again. */
export const FROM_LIST = { fromSectionList: true };

/**
 * Keys a project's page shows in another section than the one the server files them under — the server's sections are each
 * one level's, and these two read better beside what they go with.
 */
const PLACED: Record<string, string> = {
  // How each engine signs in, by subscription or by key: beside the engines' keys and Claude's subscription.
  "delivery.engine-auth": "c-ai-engine-keys",
  // The engine and model each phase runs on: beside who runs it.
  "delivery.models-by-phase": "p-execution",
};

/** The section a key of the page belongs to. */
export function sectionIdOf(entry: SettingsViewEntry): string {
  return PLACED[entry.key] ?? `${entry.homeLevel === "ORG" ? "c" : entry.homeLevel === "PLATFORM" ? "s" : "p"}-${entry.section}`;
}

const DESCRIPTIONS: Record<string, string> = {
  "p-execution": "Who runs each phase, on which engine and model, and how long a session may take.",
  "p-jira": "Which Jira issues Cruise picks up and how it moves them.",
  "p-repositories": "Where the code lives and how task branches are named.",
  "p-pr-review": "How pull requests are opened, who reviews them, when a task may leave Review, and whether its Lead merges them from Cruise.",
  "p-qa": "Hand-over to QA, bug-fix automation and rework from QA comments.",
  "p-sources": "What the phases may read from the connected sources.",
  "p-tasks": "How new tasks are keyed and announced, and who may close one as done.",
  "p-notifications": "A message is a rule: when an event happens, its text goes to these channels and mentions these people there.",
  "p-github-issues": "Take tasks from GitHub issues: with the regular sync, or within seconds through the GitHub App's webhook.",
  "s-execution-paths": "What this server runs with, for every organization on it: where clones live, the agent CLIs, how many sessions run at once and how long they may wait.",
  "s-agent-builds": "The memory the builds an agent session starts may take.",
  "s-scheduling": "How often the server polls its queue, reviews, Jira and the repositories.",
  "s-watchdog": "When a phase that stopped answering is restarted, and how long a session may run.",
  "s-agent-sessions": "How the server reads a Claude session that ran out of credit, hit a rate limit or was refused its key.",
  "s-sources": "The server's collector of the sources a task reads.",
  "s-sign-up": "Who may make an organization on this server, and what a new one starts with.",
  "s-integrations": "The integrations an organization may use only with the platform's say-so, and the GitHub App: its webhook and install link.",
  "s-invitations": "How many invitations an organization may have open and send.",
  "s-email": "The SMTP server every message of the portal is sent through.",
};

/** The server's sections, in two groups of the navigation. */
const PLATFORM_ACCESS = new Set(["s-sign-up", "s-integrations", "s-invitations", "s-email"]);

const SHORT_TITLES: Record<string, string> = {
  "p-pr-review": "PR & review",
  "p-repositories": "Repositories",
};

/** Cards within a section, in this order; a key with no card goes into the section's untitled first card. */
export const FIELD_GROUPS: Record<string, string> = {
  "delivery.jira-sync-enabled": "Sync",
  "delivery.jira-project-key": "Sync",
  "delivery.jira-ready-status": "Sync",
  "delivery.jira-sync-label": "Sync",
  "delivery.auto-jira-transitions-enabled": "Statuses",
  "delivery.jira-status-map": "Statuses",
  "delivery.jira-ai-label": "Statuses",
  "delivery.phases-by-issue-type": "Phases",
  "delivery.target-repos": "Repositories",
  "delivery.primary-repo": "Repositories",
  "delivery.base-branch": "Repositories",
  "delivery.branch-ai-marker": "Branches",
  "delivery.implement-executor": "Who runs phases",
  "delivery.analyst-executor": "Who runs phases",
  "delivery.models-by-phase": "Models",
  "delivery.engine-auth": "How engines sign in",
  "delivery.max-turns-per-phase": "Sessions",
  "delivery.auto-start-enabled": "Sessions",
  "delivery.qa-agent-resolution-mode": "Sessions",
  "delivery.approval-threshold": "Approval",
  "delivery.github-approve-phases": "Approval",
  "delivery.auto-rerequest-reviewers-enabled": "Approval",
  "delivery.repo-reviewers": "Reviewers",
  "delivery.reviewers-bots": "Reviewers",
  "delivery.frontend-paths": "Reviewers",
  "delivery.reviewers-frontend": "Reviewers",
  "delivery.early-reviewers-phase": "Early reviewers",
  "delivery.bot-reviewers-count": "Early reviewers",
  "delivery.assignee-reviewer-enabled": "Early reviewers",
  "delivery.pr-fix-ci": "Failing CI",
  "delivery.pr-fix-ci-max-attempts": "Failing CI",
  "delivery.pr-merge-enabled": "Merging",
  "delivery.pr-merge-method": "Merging",
  "delivery.pr-merge-delete-branch": "Merging",
  "delivery.close-by-role": "Closing",
  "delivery.qa-handover-enabled": "Hand-over",
  "delivery.qa-handover-notes-field": "Hand-over",
  "delivery.qa-handover-migration-field": "Hand-over",
  "delivery.qa-dev-testing-label": "Hand-over",
  "delivery.qa-bugfix-enabled": "Bug fixes",
  "delivery.qa-bugfix-auto-merge": "Bug fixes",
  "delivery.qa-bugfix-auto-rework": "Bug fixes",
  "delivery.bug-status-map": "Bug fixes",
  "delivery.rework-triage-enabled": "Rework",
  "delivery.repos-base-path": "Paths & agent CLIs",
  "delivery.claude-binary": "Paths & agent CLIs",
  "delivery.claude-models": "Models offered",
  "delivery.codex-models": "Models offered",
  "delivery.gemini-models": "Models offered",
  "delivery.max-concurrent-sessions": "Sessions",
  "delivery.session-sandbox": "Sessions",
  "delivery.git-timeout-minutes": "Timeouts",
  "delivery.http-read-timeout-seconds": "Timeouts",
};

export const GROUP_ORDER = [
  "",
  "Paths & agent CLIs",
  "Models offered",
  "Sync",
  "Statuses",
  "Phases",
  "Repositories",
  "Branches",
  "Who runs phases",
  "Models",
  "Sessions",
  "How engines sign in",
  "Approval",
  "Reviewers",
  "Early reviewers",
  "Failing CI",
  "Merging",
  "Closing",
  "Hand-over",
  "Bug fixes",
  "Rework",
  "Timeouts",
];

/** Limits, formats and connector recipes: kept under Advanced, out of the way until someone opens it (or ⌘K finds one). */
export const ADVANCED_KEYS: ReadonlySet<string> = new Set([
  "delivery.external-lease-minutes",
  "delivery.external-lease-expiry-limit",
  "delivery.qa-clarification-max-rounds",
  "delivery.chat-max-turns",
  "delivery.npm-provision-enabled",
  "delivery.jira-create-defaults",
  "delivery.jira-context-fields",
  "delivery.branch-slug-max",
  "delivery.repo-refresh-enabled",
  "delivery.pr-max-files-backend",
  "delivery.pr-max-lines-backend",
  "delivery.pr-max-files-frontend",
  "delivery.pr-title-format",
  "delivery.tdd-required",
  "delivery.run-tests-in-sessions",
  "delivery.max-handoff-doc-chars",
  "delivery.review-comment-noise-rules",
  "delivery.qa-handover-agent-wait-minutes",
  "delivery.qa-bugfix-max-review-attempts",
  "delivery.rework-evidence-window-minutes",
  "delivery.bot-github-login",
  "sources.jira",
  "sources.git",
  "sources.figma",
  "sources.confluence",
  "sources.data-api",
  "sources.cloudwatch",
  "delivery.codex-binary",
  "delivery.gemini-binary",
  "delivery.http-connect-timeout-seconds",
  "delivery.phase-start-max-prepare-minutes",
  "delivery.node-modules-warmup-wait-seconds",
  "delivery.chat-turn-timeout-minutes",
  "delivery.chat-turns-per-organization",
]);

/** How a row counts a JSON value's entries: "13 repositories" rather than a list of them. */
export const SUMMARY_NOUNS: Record<string, [string, string]> = {
  "delivery.repo-reviewers": ["repository", "repositories"],
  "delivery.target-repos": ["repository", "repositories"],
  "delivery.phases-by-issue-type": ["issue type", "issue types"],
  "delivery.jira-status-map": ["status", "statuses"],
  "delivery.bug-status-map": ["status", "statuses"],
  "delivery.models-by-phase": ["phase", "phases"],
  "delivery.claude-models": ["model", "models"],
  "delivery.codex-models": ["model", "models"],
  "delivery.gemini-models": ["model", "models"],
  "delivery.review-comment-noise-rules": ["rule", "rules"],
  "delivery.jira-create-defaults": ["field", "fields"],
  "delivery.jira-context-fields": ["field", "fields"],
  "delivery.github-intake-type-labels": ["label", "labels"],
  "delivery.engine-auth": ["engine", "engines"],
  "delivery.close-by-role": ["role", "roles"],
};

/** The project's sections in the order a project is set up: where its work comes from, where its code lives, then the rest. */
const SECTION_ORDER = ["p-jira", "p-repositories", "p-execution", "y-agents", "y-prompts", "p-pr-review", "p-qa", "p-tasks", "p-notifications", "p-github-issues", "p-sources"];

/**
 * A page's sections of settings: the project's (or the server's) keys — a project's in [SECTION_ORDER] — then the
 * organization's connections in the server's order. [entries] are the view's unless given.
 */
export function settingSections(view: SettingsView, entries: SettingsViewEntry[] = view.entries): WorkspaceSection[] {
  const byId = new Map<string, WorkspaceSection>();
  // A key shown in another section (PLACED) joins it last: the sections keep the server's order.
  const placedLast = [...entries.filter((entry) => !(entry.key in PLACED)), ...entries.filter((entry) => entry.key in PLACED)];
  for (const entry of placedLast) {
    if (entry.key === JIRA_OAUTH) continue;
    const id = sectionIdOf(entry);
    let section = byId.get(id);
    if (!section) {
      // The section as its id names it — of its own level, under its own title — whichever key opens it.
      const level = id.startsWith("c-") ? "ORG" : id.startsWith("s-") ? "PLATFORM" : "PROJECT";
      const name = id.slice(2);
      const kind: SectionKind = level === "ORG" ? "connection" : "project";
      const title = sectionTitle(level, name);
      section = {
        id,
        kind,
        group: level === "PLATFORM" ? (PLATFORM_ACCESS.has(id) ? "Access" : "Server") : GROUP_LABELS[kind],
        title,
        shortTitle: SHORT_TITLES[id] ?? title,
        description:
          kind === "connection"
            ? (connectionOf(name)?.description ?? `${view.organization?.name ?? "The organization"}'s connection.`)
            : (DESCRIPTIONS[id] ?? ""),
        entries: [],
      };
      byId.set(id, section);
    }
    section.entries.push(entry);
  }
  // Jira connected through Atlassian is connected whatever its token's keys say.
  const atlassian = entries.some((entry) => entry.key === JIRA_OAUTH && entry.hasValue);
  for (const section of byId.values()) {
    if (section.kind !== "connection") continue;
    const secrets = section.entries.filter((entry) => entry.encrypted);
    section.connected = (section.id === "c-jira" && atlassian) || secrets.length === 0 || secrets.some((entry) => entry.hasValue);
    if (section.id === "c-files") Object.assign(section, filesState(section.entries));
    if (section.id === "c-test-server") Object.assign(section, testServerState(section.entries));
  }
  const all = [...byId.values()];
  // Array.sort is stable: a section this list does not name keeps the server's place after the named ones.
  const project = all.filter((s) => s.kind === "project").sort((a, b) => rankOf(a.id) - rankOf(b.id));
  return [...project, ...all.filter((s) => s.kind === "connection")];
}

/**
 * Organization settings' AI Engine API: what the organization's agent sessions sign in with — Claude's API key or
 * subscription, and the other engines' API keys — on one page.
 */
export const ENGINES_SECTION = "c-ai-engine-keys";

/** The card of the other engines' API keys on AI Engine API, below Claude's own cards. */
export const OTHER_ENGINES_CARD = "Codex and Gemini";

/** The card of a project's Engine auth on its AI Engine API, below the engines' keys. */
export const ENGINE_AUTH_CARD = FIELD_GROUPS["delivery.engine-auth"];

/** Where section [id] stands among a project's: by [SECTION_ORDER], a section it does not name after the named ones. */
function rankOf(id: string): number {
  const at = SECTION_ORDER.indexOf(id);
  return at === -1 ? SECTION_ORDER.length : at;
}

/** A project's Claude credentials as a connection of their own: what [withClaudeInEngines] takes into AI Engine API. */
export const CLAUDE_SECTION = "c-claude";

/**
 * A project page's connections with Claude's among the other engines': one AI Engine API section, as on Organization
 * settings, set as soon as any engine is.
 */
export function withClaudeInEngines(sections: WorkspaceSection[]): WorkspaceSection[] {
  const claude = sections.find((s) => s.id === CLAUDE_SECTION);
  if (!claude) return sections;
  const engines = sections.find((s) => s.id === ENGINES_SECTION);
  if (!engines) return sections.map((s) => (s === claude ? { ...claude, id: ENGINES_SECTION, title: AI_ENGINES_INTEGRATION.title } : s));
  const merged = { ...engines, entries: [...claude.entries, ...engines.entries], connected: Boolean(claude.connected || engines.connected) };
  return sections.filter((s) => s !== claude).map((s) => (s === engines ? merged : s));
}

/** What Organization settings shows: its forms (Profile, Claude's credentials, Danger zone) only where the server offers them. */
export interface OrgPageOptions {
  /**
   * The server offers the Claude subscription pages: Profile, Claude's credentials on AI Engine API and Danger zone, and no
   * Claude connection of its own.
   */
  claudePages: boolean;
}

/**
 * Organization settings' sections: its own forms (Profile, Prompts), a section per connection — AI Engine API with Claude's
 * credentials among them —, Other settings, the defaults it holds for its projects, and Danger zone apart. [view] is the
 * organization's page.
 */
export function orgSections(view: SettingsView | undefined, { claudePages }: OrgPageOptions): WorkspaceSection[] {
  const entries = view ? view.entries.filter((entry) => !(claudePages && entry.section === "claude")) : [];
  const connections = view ? settingSections(view, entries) : [];
  const other = otherSection(view, "Connections");
  const held = view?.projectDefaults.filter((entry) => entry.rowId !== null).length ?? 0;
  // AI Engine API is set as soon as any engine is: Claude's API key or token counts as much as another engine's key.
  const claudeSet = claudePages && !!view?.entries.some((entry) => entry.section === "claude" && entry.encrypted && entry.hasValue);
  return [
    ...(claudePages ? [pageSection("profile", "Profile", "page", "Organization")] : []),
    pageSection("prompts", "Prompts", "page", "Organization"),
    ...connections.map((section) => {
      const connected = section.connected || (section.id === ENGINES_SECTION && claudeSet);
      return { ...section, connected, right: connected ? undefined : (section.status ?? "Not set") };
    }),
    ...(other ? [other] : []),
    pageSection("defaults", "Defaults for projects", "project", "Projects", {
      shortTitle: "Defaults",
      description: `What every project of ${view?.organization?.name ?? "the organization"} starts from. A project that sets its own value keeps it; Reset to organization in its settings brings this one back.`,
      entries: view?.projectDefaults ?? [],
      right: String(held),
    }),
    ...(claudePages ? [pageSection("danger", "Danger zone", "page", "", { tone: "danger" })] : []),
  ];
}

/** The section an old `?tab=` of Organization settings names (Atlassian's return, links kept from before). */
export function orgSectionOfTab(tab: string | null, sections: WorkspaceSection[]): string | undefined {
  if (!tab) return undefined;
  if (tab === "connections") return sections.find((s) => s.id === "c-jira")?.id ?? sections.find((s) => s.kind === "connection")?.id;
  return sections.some((s) => s.id === tab) ? tab : undefined;
}

/** Platform settings' sections: the server's keys in two groups (Server, Access), then Other settings. */
export function platformSections(view: SettingsView | undefined): WorkspaceSection[] {
  if (!view) return [];
  const other = otherSection(view, "Access");
  return [...settingSections(view).sort((a, b) => Number(PLATFORM_ACCESS.has(a.id)) - Number(PLATFORM_ACCESS.has(b.id))), ...(other ? [other] : [])];
}
