import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import { BookOpen, Check, Loader2, RefreshCw } from "lucide-react";
import { deliveryApi } from "@/features/delivery/api";
import { phaseLabel } from "@/features/delivery/phaseLabels";
import { NewProjectDialog } from "@/features/projects/NewProjectDialog";
import { settingsApi } from "@/features/settings/api";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { projectPath, orgPath } from "@/shared/routes";
import { CONNECTION_SECTION, ORG_SECTION, PROJECT_SECTION } from "@/features/settings/workspace/sections";
import { HowToUseModal } from "@/shared/ui/HowToUseModal";
import { cn } from "@/shared/ui/utils";
import type { Checklist, ChecklistStep, ChecklistStepId } from "./checklist";
import { useQaAvailable } from "./hooks";

const META: Record<ChecklistStepId, { title: string; why: string }> = {
  profile: { title: "Organization profile", why: "The name and website your team sees." },
  connections: {
    title: "Connect GitHub",
    why: "Agents open pull requests in GitHub. Jira is optional: connect it to take issues from it, or make tasks in Cruise.",
  },
  agents: { title: "Connect your own agent", why: "Agent sessions run on your own runner until hosted runs open." },
  engine: { title: "AI engine", why: "Agent sessions run on an AI engine your organization connects." },
  project: { title: "First project", why: "Where tasks, their documents and your team's access live." },
  team: { title: "Invite your team", why: "Invite developers, QA and leads, each with a role." },
};

/** Step `team` of an organization without QA: it has no QA role to give. */
const TEAM_WITHOUT_QA = { title: "Invite your team", why: "Invite developers and leads, each with a role." };

/**
 * Step `engine` in the organization's own words: Claude by its subscription's token — or its API key, when its projects
 * run Claude by one — or any other engine the portal runs, by that engine's key. One of them is enough.
 */
function engineMeta(step: ChecklistStep): { title: string; why: string } {
  const claude = step.method === "API_KEY" ? "Claude by its Anthropic API key" : "Claude by its subscription token";
  const others = step.others?.length ? `, or ${step.others.join(" or ")} by an API key` : "";
  return { title: "AI engine", why: `Agent sessions run on an AI engine your organization connects: ${claude}${others}. One is enough.` };
}


/** The brief to open for "Read the developer agent brief" (step `agents`): the same text the Agents tab's button shows. */
const DEVELOPER_BRIEF = { key: "implement", title: "Cruise external agent — the IMPLEMENT brief" };

/** The checklist's steps, in the order the server sent them. */
export function ChecklistSteps({ checklist }: { checklist: Checklist }) {
  const [creatingProject, setCreatingProject] = useState(false);
  const [brief, setBrief] = useState<{ key: string; title: string } | null>(null);
  const projectKey = checklist.steps.find((step) => step.id === "project")?.projectKey ?? null;
  const briefText = useQuery({
    queryKey: ["delivery", "agent-brief", brief?.key],
    queryFn: () => deliveryApi.agentBrief(brief!.key),
    enabled: brief !== null,
    staleTime: 300_000,
  });

  return (
    <>
      <ol className="space-y-3">
        {checklist.steps.map((step) => (
          <StepRow key={step.id} step={step} projectKey={projectKey} onCreateProject={() => setCreatingProject(true)} onReadBrief={() => setBrief(DEVELOPER_BRIEF)} />
        ))}
      </ol>
      {creatingProject && <NewProjectDialog onClose={() => setCreatingProject(false)} />}
      {brief && briefText.data !== undefined && <HowToUseModal title={brief.title} content={briefText.data} onClose={() => setBrief(null)} />}
    </>
  );
}

function StepRow({
  step,
  projectKey,
  onCreateProject,
  onReadBrief,
}: {
  step: ChecklistStep;
  projectKey: string | null;
  onCreateProject: () => void;
  onReadBrief: () => void;
}) {
  const qa = useQaAvailable();
  const meta = step.id === "engine" ? engineMeta(step) : step.id === "team" && !qa ? TEAM_WITHOUT_QA : META[step.id];
  return (
    <li className={cn("flex flex-wrap items-start gap-4 rounded-xl border bg-surface p-4", step.done ? "border-gray-200" : "border-gray-200")}>
      <span
        aria-hidden="true"
        className={cn(
          "mt-0.5 inline-grid h-6 w-6 shrink-0 place-items-center rounded-full",
          step.done ? "bg-emerald-100 text-emerald-700" : "bg-gray-100 text-gray-400",
        )}
      >
        {step.done && <Check className="h-3.5 w-3.5" />}
      </span>
      <div className="min-w-[240px] flex-1">
        <p className="text-sm font-semibold text-gray-900">{meta.title}</p>
        <p className="mt-0.5 text-[13px] text-gray-600">{meta.why}</p>
        {step.summary && <p className="mt-1 text-[13px] text-gray-700">{step.summary}</p>}
        {step.id === "engine" && !!step.connected?.length && (
          <p className="mt-1 text-[13px] text-gray-700">Connected: {step.connected.join(", ")}</p>
        )}
        {!step.done && step.missing.length > 0 && (
          <p className="mt-1 text-[13px] text-amber-700">
            Missing: {(step.id === "agents" ? step.missing.map(phaseLabel) : step.missing).join(", ")}
          </p>
        )}
        {step.id === "connections" && (
          <div className="mt-2 flex flex-col gap-1.5">
            {step.jiraConfigured && <LiveCheck name="jira" label="Jira" />}
            {step.githubConfigured && <LiveCheck name="github" label="GitHub" />}
          </div>
        )}
      </div>
      <div className="flex shrink-0 flex-wrap items-center gap-2">
        <StepAction step={step} projectKey={projectKey} onCreateProject={onCreateProject} onReadBrief={onReadBrief} />
      </div>
    </li>
  );
}

const ACTION = "inline-flex h-8 items-center gap-1.5 rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-700 hover:bg-gray-50";
const PRIMARY_ACTION = "inline-flex h-8 items-center gap-1.5 rounded-lg bg-blue-600 px-3 text-[13px] font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500";

function StepAction({
  step,
  projectKey,
  onCreateProject,
  onReadBrief,
}: {
  step: ChecklistStep;
  projectKey: string | null;
  onCreateProject: () => void;
  onReadBrief: () => void;
}) {
  const orgSlug = useOrgSlug();
  switch (step.id) {
    case "profile":
      return (
        <Link to={orgPath(orgSlug, "settings", `section=${ORG_SECTION.profile}`)} className={ACTION}>
          Edit
        </Link>
      );
    case "connections":
      return (
        <>
          <Link to={orgPath(orgSlug, "settings", `section=${CONNECTION_SECTION.github}`)} className={PRIMARY_ACTION}>
            Connect GitHub
          </Link>
          <Link to={orgPath(orgSlug, "settings", `section=${CONNECTION_SECTION.jira}`)} className={ACTION}>
            Connect Jira
          </Link>
        </>
      );
    case "agents":
      return (
        <>
          {projectKey && (
            <Link to={projectPath(orgSlug, projectKey, "settings", `section=${PROJECT_SECTION.agents}`)} className={ACTION}>
              Open Agents
            </Link>
          )}
          <button type="button" onClick={onReadBrief} className={ACTION}>
            <BookOpen className="h-3.5 w-3.5" aria-hidden="true" />
            Read the developer agent brief
          </button>
        </>
      );
    case "engine":
      // Claude's is the first offered while nothing is connected; once another engine is, it is one more to add.
      return (
        <>
          <Link to={orgPath(orgSlug, "settings", `section=${CONNECTION_SECTION.engines}`)} className={step.done && !step.claude ? ACTION : PRIMARY_ACTION}>
            {step.method === "API_KEY" ? "Add Claude key" : "Add Claude token"}
          </Link>
          {!!step.others?.length && (
            <Link to={orgPath(orgSlug, "settings", `section=${CONNECTION_SECTION.engines}`)} className={ACTION}>
              Add a {step.others.join(" or ")} key
            </Link>
          )}
        </>
      );
    case "project":
      return projectKey ? (
        <Link to={projectPath(orgSlug, projectKey, "settings")} className={ACTION}>
          Open project settings
        </Link>
      ) : (
        <button type="button" onClick={onCreateProject} className={PRIMARY_ACTION}>
          Create project
        </button>
      );
    case "team":
      return (
        <Link to={orgPath(orgSlug, "members", "invite=1")} className={PRIMARY_ACTION}>
          Invite people
        </Link>
      );
    default:
      return null;
  }
}

/** The live check of [name] ("Check failed: {sentence}" with Check again) — run once for a configured connection. */
function LiveCheck({ name, label }: { name: "jira" | "github"; label: string }) {
  const { data, isFetching, isError, error, refetch } = useQuery({
    queryKey: ["org-checklist-health", name],
    queryFn: () => settingsApi.testIntegration(name, "ORG"),
    staleTime: 60_000,
    // Run once, then only on "Check again" — not once per focus the global retry: 1 / refetchOnWindowFocus
    // defaults would otherwise add, doubling an already-failing call.
    retry: false,
    refetchOnWindowFocus: false,
  });
  const failed = isError || (data && data.status !== "UP");
  const reason = isError ? apiErrorMessage(error, "Connection failed") : (data?.reason ?? "Connection failed");

  return (
    <div className="flex flex-wrap items-center gap-2 text-[13px]">
      {isFetching ? (
        <span className="inline-flex items-center gap-1.5 text-gray-500">
          <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" /> Checking {label}…
        </span>
      ) : failed ? (
        <span className="text-red-700">
          {label}: Check failed: {reason}
        </span>
      ) : (
        <span className="text-emerald-700">{label}: connection OK</span>
      )}
      <button type="button" onClick={() => void refetch()} className="inline-flex items-center gap-1 text-gray-600 hover:text-gray-800">
        <RefreshCw className="h-3 w-3" aria-hidden="true" /> Check again
      </button>
    </div>
  );
}
