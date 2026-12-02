import { Link, useLocation, type To } from "react-router-dom";
import { AgentsSettings } from "@/features/delivery/AgentsSettings";
import { GitHubWebhookPanel } from "@/features/delivery/GitHubWebhookPanel";
import { JiraFieldsPanel } from "@/features/delivery/JiraFieldsPanel";
import { RepoInitPanel } from "@/features/delivery/RepoInitPanel";
import { useClaudeSubscriptionPages } from "@/features/organization/hooks";
import { PromptsSettings } from "@/features/prompts/PromptsSettings";
import { ClaudeSubscriptionRow } from "@/features/settings/ClaudeSubscriptionRow";
import { useSettingsView } from "@/features/settings/hooks";
import { JiraSyncOverlapWarning } from "@/features/settings/JiraSyncOverlapWarning";
import { NotificationsSection } from "@/features/settings/notifications/NotificationsSection";
import { relatedValues } from "@/features/settings/values";
import { ProjectConnectionBanner } from "@/features/settings/workspace/ConnectionBanner";
import {
  CONNECTION_SECTION,
  ENGINE_AUTH_CARD,
  FORMER_PROJECT_SECTIONS,
  NAV_GROUP,
  OTHER_ENGINES_CARD,
  PROJECT_SECTION,
  projectLabels,
  withClaudeInEngines,
  withProjectQaSection,
  workspaceSections,
} from "@/features/settings/workspace/sections";
import { NEW_TASKS_RUN_WITH_SKILLS } from "@/features/skills/mapping";
import { PhaseSkillsSection } from "@/features/skills/phases/PhaseSkillsSection";
import { usePhaseSkillsDraft } from "@/features/skills/usePhaseSkillsDraft";
import { ProjectQaSwitch } from "@/features/projects/ProjectQaSwitch";
import { OwnSectionView, SettingsWorkspace, type SettingsPageConfig } from "@/features/settings/workspace/SettingsWorkspace";
import { ORG_MANAGED_SECTIONS, useSettingsAccess } from "@/features/settings/workspace/useSettingsAccess";
import type { SettingsViewEntry } from "@/features/settings/api";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { DEMO_READ_ONLY } from "@/shared/roles";
import { orgPath, PROFILE_ROUTE, useProjectKey } from "@/shared/routes";

/**
 * The open project's Settings: the project's own and its organization's keys in sections, and the prompts its sessions are
 * given (Prompts) — a manager's, a Project Manager's or a Lead's — and the agents (Agents). The person's own
 * GitHub tokens are on My profile. The organization's connections are edited on Organization settings; a project value here may
 * override one of them. The server's own settings live on `/admin/settings`. A section is opened by its address
 * (`?section=p-agents`, and `&field=` for one setting). A demo account sees all of it read-only, and the page says why.
 */
export function SettingsPage() {
  const projectKey = useProjectKey();
  // Another project's settings start with a draft of their own.
  return <ProjectSettings key={projectKey} />;
}

/** On a Project Manager's or Lead's page: the keys only an organization manager changes. */
const orgManagedEntry = (entry: SettingsViewEntry) => ORG_MANAGED_SECTIONS.includes(entry.section);

function ProjectSettings() {
  const access = useSettingsAccess();
  const { canManage, canManageOrg, canSeeSettings, readOnly } = access;
  const orgSlug = useOrgSlug();
  const locationState = useLocation().state as { newProject?: boolean } | null;
  // A project a manager has just made (the Projects page sends them here) opens on its Jira section, with a word on where to start.
  const newProject = locationState?.newProject === true && canManage;
  const { data: view, error, refetch } = useSettingsView("PROJECT", canSeeSettings);
  // Phases & skills: its changes are kept here, beside the page's draft, so moving between sections keeps them too.
  const skills = usePhaseSkillsDraft(canSeeSettings);
  const claudeRow = useClaudeSubscriptionPages();
  // The QA section is there with or without QA settings: it holds the project's QA switch.
  // Claude's credentials are one of the AI engines', as on Organization settings: one AI Engine API section.
  const base = claudeRow ? withClaudeInEngines(workspaceSections(view, access)) : workspaceSections(view, access);
  const sections = canManage ? withProjectQaSection(base) : base;
  const organization = view?.organization?.name ?? "the organization";
  const project = view?.project?.name ?? "this project";
  const waiting = canSeeSettings && !view;
  const projectSections = sections.filter((s) => s.kind === "project" || s.kind === "connection");
  // A connection's section: on this page where it is listed, else on Organization settings — for whoever may open them.
  const sectionLink = (sectionId: string): To | null =>
    sections.some((s) => s.id === sectionId) ? { search: `?section=${sectionId}` } : canManageOrg ? orgPath(orgSlug, "settings", `section=${sectionId}`) : null;

  const config: SettingsPageConfig = {
    level: "PROJECT",
    title: "Settings",
    crumb: view?.organization && view.project ? `${view.organization.name} / ${view.project.name}` : undefined,
    view,
    status: { error, retry: () => void refetch(), what: "the project's settings" },
    waiting,
    sections,
    groupNotes: { [NAV_GROUP.project]: view?.project?.name, [NAV_GROUP.connections]: view?.organization ? `from ${organization}` : undefined },
    fallback: canSeeSettings && (waiting || projectSections.length > 0) ? (projectSections[0]?.id ?? "p-") : (sections.find((s) => s.kind === "page")?.id ?? ""),
    startSection: newProject ? PROJECT_SECTION.jira : undefined,
    // Claude had a connection of its own here; its links still open where its credentials are now.
    sectionAliases: { ...FORMER_PROJECT_SECTIONS, ...(claudeRow ? { [CONNECTION_SECTION.claude]: CONNECTION_SECTION.engines } : {}) },
    notice: newProject ? (
      <p role="status" className="rounded-lg border border-blue-200 bg-blue-50 px-4 py-3 text-sm text-blue-800">
        New project: choose its Jira project and repositories, then turn on Jira sync.
      </p>
    ) : readOnly ? (
      <p role="status" className="rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-900">
        {readOnly}
      </p>
    ) : undefined,
    // A Project Manager's or Lead's page leads nowhere they cannot go: no way to Organization settings, and the subscription and
    // engine keys read-only.
    labels: canManageOrg ? projectLabels(project) : { ...projectLabels(project), orgLink: false },
    orgManaged: canManageOrg ? undefined : orgManagedEntry,
    readOnlyNote: readOnly ? DEMO_READ_ONLY : undefined,
    // The skills of each phase are saved through their own endpoint, with the page's Save changes.
    companion: canManage ? skills.companion : undefined,
    page: (section) => {
      if (section.id === PROJECT_SECTION.prompts) return <PromptsSettings level="PROJECT" />;
      if (section.id === PROJECT_SECTION.agents) return <OwnSectionView title="Agents">{<AgentsSettings />}</OwnSectionView>;
      // Without QA the section has no setting of its own: the switch is all of it.
      if (section.id === PROJECT_SECTION.qa && section.entries.length === 0) return <OwnSectionView title="QA">{<ProjectQaSwitch />}</OwnSectionView>;
      return null;
    },
    extras: (section, { draft }) => ({
      banner:
        section.kind === "connection" ? (
          <ProjectConnectionBanner
            section={section}
            draft={draft}
            organization={organization}
            project={project}
            orgLink={canManageOrg}
            orgManaged={!canManageOrg && section.entries.some(orgManagedEntry)}
          />
        ) : undefined,
      notice: section.id === PROJECT_SECTION.jira && view ? <JiraSyncOverlapWarning overlaps={view.jiraSyncOverlaps ?? []} /> : undefined,
      // A demo account's page acts on nothing: no repository, webhook, Jira field or QA switch panel.
      panel: readOnly
        ? undefined
        : section.id === PROJECT_SECTION.jira && view ? (
          <JiraFieldsPanel issueKeyHint={relatedValues(view.entries).jiraProjectKey} />
        ) : section.id === PROJECT_SECTION.repositories ? (
          <RepoInitPanel />
        ) : section.id === PROJECT_SECTION.githubIssues ? (
          <GitHubWebhookPanel />
        ) : section.id === PROJECT_SECTION.qa ? (
          <ProjectQaSwitch />
        ) : undefined,
      // The subscription's own row works through the organization's Claude endpoints: an organization manager's.
      rows:
        section.id === CONNECTION_SECTION.engines && claudeRow && view && canManageOrg ? (
          (field) => {
            const keys = [field("OPENAI_API_KEY", false), field("GEMINI_API_KEY", false)].filter(Boolean);
            const auth = field("delivery.engine-auth", false);
            return (
              <>
                <ClaudeSubscriptionRow view={view} title="Claude" />
                {keys.length > 0 && (
                  <div className="rounded-xl border border-gray-200 bg-surface">
                    <h3 className="px-[var(--row-px)] pb-1 pt-[clamp(10px,var(--row-py),16px)] text-[15px] font-semibold text-gray-900">
                      {OTHER_ENGINES_CARD}
                    </h3>
                    {keys}
                  </div>
                )}
                {auth && (
                  <div className="rounded-xl border border-gray-200 bg-surface">
                    <h3 className="px-[var(--row-px)] pb-1 pt-[clamp(10px,var(--row-py),16px)] text-[15px] font-semibold text-gray-900">
                      {ENGINE_AUTH_CARD}
                    </h3>
                    {auth}
                  </div>
                )}
              </>
            );
          }
        ) : section.id === PROJECT_SECTION.notifications ? (
          (field) => <NotificationsSection section={section} draft={draft} field={field} organization={organization} linkTo={sectionLink} />
        ) : section.id === PROJECT_SECTION.skills ? (
          (field) => (
            <PhaseSkillsSection
              draft={skills}
              toggle={field(NEW_TASKS_RUN_WITH_SKILLS)}
              toggleOnPage={!!view?.entries.some((entry) => entry.key === NEW_TASKS_RUN_WITH_SKILLS)}
              readOnly={!canManage}
            />
          )
        ) : undefined,
    }),
  };
  // Somebody with no role in the project sees none of its settings: the page says so, and where their own things are.
  if (!waiting && sections.length === 0) return <NothingToSee />;
  return <SettingsWorkspace config={config} />;
}

function NothingToSee() {
  return (
    <div className="mx-auto w-full max-w-[1120px]">
      <h1 className="text-2xl font-bold tracking-tight text-gray-900">Settings</h1>
      <p className="mt-4 max-w-prose text-sm text-gray-600">
        None of this project's settings are yours to see: they are for its managers, leads, developers and testers. Your GitHub
        tokens and sign-in methods are on{" "}
        <Link to={PROFILE_ROUTE} className="font-medium text-link hover:underline">
          My profile
        </Link>
        .
      </p>
    </div>
  );
}
