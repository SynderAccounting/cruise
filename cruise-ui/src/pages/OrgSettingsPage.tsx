import { useMemo, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Plus } from "lucide-react";
import { useAuth, useCurrentMembership, useOrgSlug } from "@/shared/hooks/useAuth";
import { projectPath } from "@/shared/routes";
import type { SettingsView, SettingsViewEntry } from "@/features/settings/api";
import { keyText, sectionTitle } from "@/features/settings/fieldMeta";
import { useSettingsView } from "@/features/settings/hooks";
import { GitHubAppConnectReturn, GitHubAppPanel } from "@/features/settings/GitHubApp";
import { JiraAtlassianPanel, JiraConnectReturn } from "@/features/settings/JiraAtlassian";
import { ViewStatus } from "@/features/settings/ViewStatus";
import { OrgConnectionBanner, SlackRequestUrls } from "@/features/settings/workspace/ConnectionBanner";
import { CONNECTION_SECTION, ORG_SECTION, OTHER_ENGINES_CARD, orgLabels, orgSectionOfTab, orgSections } from "@/features/settings/workspace/sections";
import { OwnSectionView, SettingsWorkspace, type SettingsPageConfig } from "@/features/settings/workspace/SettingsWorkspace";
import type { SettingsDraft } from "@/features/settings/workspace/useSettingsDraft";
import { PromptsSettings } from "@/features/prompts/PromptsSettings";
import { useClaudeSubscriptionPages, useOrganization } from "@/features/organization/hooks";
import { OrgProfileTab } from "@/features/organization/OrgProfileTab";
import { OrgQaSwitch } from "@/features/organization/OrgQaSwitch";
import { OrgClaudeCredentials, OrgClaudeProjects } from "@/features/organization/OrgClaude";
import { OrgDangerZoneTab } from "@/features/organization/OrgDangerZoneTab";
import { SkillsSettingsSection } from "@/features/skills/SkillsSettingsSection";
import { useSkillsInstalled } from "@/features/skills/hooks";

/**
 * Organization settings (on the settings workspace): what every project of the organization starts from — its
 * Profile and Prompts, a section per connection — AI Engine API holds Claude's API key and subscription with the other
 * engines' keys, and Skills after it the library of skills —, the defaults it holds for its projects, and its Danger
 * zone. Its managers only: the API answers anyone else 403. The section is in the address (`?section=c-jira`); an old
 * `?tab=` (Atlassian's return, links from before) or `?section=claude` opens its section. A server without the Claude
 * subscription pages (`capabilities.claudeSubscription` false) shows the connections — the Claude subscription's among
 * them — Skills, Prompts and the defaults alone.
 */
export function OrgSettingsPage() {
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  if (!manager) {
    return (
      <div className="mx-auto w-full max-w-[1120px]">
        <h1 className="text-2xl font-bold tracking-tight text-gray-900">Organization settings</h1>
        <p className="mt-2 text-sm text-gray-600">Only the organization's managers see this page.</p>
      </div>
    );
  }
  return <OrgSettings />;
}

function OrgSettings() {
  const organizationName = useCurrentMembership()?.name ?? "Your organization";
  const claudePages = useClaudeSubscriptionPages();
  const { data: organization } = useOrganization();
  const { data: view, error, refetch } = useSettingsView("ORG");
  const [params] = useSearchParams();
  const skillsInstalled = useSkillsInstalled();
  const sections = useMemo(() => orgSections(view, { claudePages, skillsInstalled }), [view, claudePages, skillsInstalled]);
  // The draft holds the organization's keys and every project setting it may hold a default of.
  const draftView = useMemo<SettingsView | undefined>(() => view && { ...view, entries: sections.flatMap((section) => section.entries) }, [view, sections]);
  const name = view?.organization?.name ?? organizationName;

  const config: SettingsPageConfig = {
    level: "ORG",
    title: "Organization settings",
    crumb: name,
    view: draftView,
    status: { error, retry: () => void refetch(), what: "the organization's settings" },
    waiting: !view,
    sections,
    fallback: claudePages ? ORG_SECTION.profile : (sections.find((s) => s.kind === "connection")?.id ?? ORG_SECTION.prompts),
    startSection: orgSectionOfTab(params.get("tab"), sections),
    // Claude had a page of its own; its links still open where its credentials are now.
    sectionAliases: claudePages ? { claude: CONNECTION_SECTION.engines } : undefined,
    // Atlassian sends the manager back here (`?tab=connections&jira-state=…`), GitHub too (`?tab=c-github&github-app-state=…`):
    // the connection is completed on arrival.
    notice: (
      <>
        <JiraConnectReturn />
        <GitHubAppConnectReturn />
      </>
    ),
    labels: orgLabels(name),
    page: (section) => {
      if (section.id === ORG_SECTION.profile) {
        return (
          <OwnSectionView title="Profile">
            {organization ? (
              <div className="space-y-4">
                <OrgProfileTab key={organization.id} organization={organization} />
                <OrgQaSwitch organization={organization} />
              </div>
            ) : (
              <Loading />
            )}
          </OwnSectionView>
        );
      }
      if (section.id === ORG_SECTION.prompts) return <PromptsSettings level="ORG" />;
      if (section.id === ORG_SECTION.skills) return <SkillsSettingsSection />;
      if (section.id === ORG_SECTION.danger) {
        return (
          <OwnSectionView title="Danger zone">
            {organization ? <OrgDangerZoneTab organization={{ id: organization.id, name: organization.name }} /> : <Loading />}
          </OwnSectionView>
        );
      }
      return null;
    },
    extras: (section, { draft, focusField }) => {
      if (section.kind === "connection") {
        return {
          banner: <OrgConnectionBanner section={section} draft={draft} />,
          notice:
            section.id === CONNECTION_SECTION.jira ? (
              <JiraAtlassianPanel />
            ) : section.id === CONNECTION_SECTION.github ? (
              <GitHubAppPanel />
            ) : section.id === CONNECTION_SECTION.engines && claudePages ? (
              organization ? (
                <OrgClaudeCredentials organization={organization} />
              ) : (
                <Loading />
              )
            ) : undefined,
          panel:
            section.id === CONNECTION_SECTION.slack && organization?.slug ? (
              <SlackRequestUrls slug={organization.slug} />
            ) : section.id === CONNECTION_SECTION.engines && claudePages ? (
              <OrgClaudeProjects />
            ) : undefined,
          // Below Claude's cards, the other engines' keys in a card of their own.
          cardOf: section.id === CONNECTION_SECTION.engines && claudePages ? () => OTHER_ENGINES_CARD : undefined,
        };
      }
      if (section.id !== ORG_SECTION.defaults) return {};
      return {
        toolbar: <AddDefault entries={section.entries} draft={draft} onAdded={focusField} />,
        // A default shows once the organization holds it, or once it is added and until it is cancelled.
        include: (entry, state) => entry.rowId !== null || state.added || state.dirty,
        cardOf: (entry) => sectionTitle("PROJECT", entry.section),
        fold: false,
        noteOf: (entry) => <Followers entry={entry} />,
      };
    },
  };
  return <SettingsWorkspace config={config} />;
}

function Loading() {
  return <ViewStatus error={null} retry={() => undefined} what="the organization" />;
}

/**
 * Add default: every project setting the organization may hold a default of and does not yet, in the sections of the project
 * page. A pick shows it as a new default — its built-in value a change already — with its control focused.
 */
function AddDefault({ entries, draft, onAdded }: { entries: SettingsViewEntry[]; draft: SettingsDraft; onAdded: (key: string) => void }) {
  const [choice, setChoice] = useState("");
  const addable = entries.filter((entry) => entry.rowId === null && !draft.state(entry).added);
  if (addable.length === 0) return null;
  const bySection = new Map<string, SettingsViewEntry[]>();
  for (const entry of addable) bySection.set(entry.section, [...(bySection.get(entry.section) ?? []), entry]);
  const add = (key: string) => {
    const entry = addable.find((candidate) => candidate.key === key);
    if (!entry) return;
    draft.open(entry, true);
    onAdded(key);
    setChoice("");
  };
  return (
    <label className="relative flex h-9 items-center gap-2 rounded-lg border border-gray-300 bg-surface pl-3 pr-2 text-[13px] font-medium text-gray-800 hover:bg-gray-50">
      <Plus className="h-4 w-4 shrink-0" aria-hidden="true" />
      Add default
      <select
        value={choice}
        onChange={(event) => add(event.target.value)}
        aria-label="Add a default for projects"
        className="absolute inset-0 cursor-pointer opacity-0"
      >
        <option value="">Choose a project setting…</option>
        {[...bySection.entries()].map(([section, list]) => (
          <optgroup key={section} label={sectionTitle("PROJECT", section)}>
            {list.map((entry) => (
              <option key={entry.key} value={entry.key}>
                {keyText(entry.key).label}
              </option>
            ))}
          </optgroup>
        ))}
      </select>
    </label>
  );
}

/** Under a default: the projects that keep a value of their own, or that every project follows it. */
function Followers({ entry }: { entry: SettingsViewEntry }) {
  const orgSlug = useOrgSlug();
  if (entry.overriddenIn.length === 0) return <>Every project follows it.</>;
  return (
    <>
      Set for themselves in:{" "}
      {entry.overriddenIn.map((project, i) => (
        <span key={project.id}>
          {i > 0 && ", "}
          <Link to={projectPath(orgSlug, project.key, "settings", `field=${encodeURIComponent(entry.key)}`)} className="font-medium text-link hover:underline">
            {project.name}
          </Link>
        </span>
      ))}
    </>
  );
}
