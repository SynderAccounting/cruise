import { useState } from "react";
import { Link } from "react-router-dom";
import { ArrowUpRight, Info } from "lucide-react";
import { currentMembership, currentProject, useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath } from "@/shared/routes";
import { useApplyToRunningOffer } from "@/features/delivery/task/settings/ApplyToRunningTasks";
import { useLocalSessions } from "@/features/organization/hooks";
import { ViewStatus } from "@/features/settings/ViewStatus";
import { ORG_SECTION } from "@/features/settings/workspace/sections";
import type { PromptLevel, PromptTemplateView } from "./api";
import { usePrompts } from "./hooks";
import { PromptCard } from "./PromptCard";
import { PromptPreviewModal } from "./PromptPreviewModal";
import type { PreviewTask } from "./text";

/**
 * The prompts of a level, a card each — the five phases' and Project rules: the open project's (its Settings → Prompts,
 * where what is not set follows the organization's, else Cruise's built-in text) or the organization's, the default for
 * every project (Organization settings → Prompts). Everyone with the page may read them; the server says who may edit
 * each (`canEdit`). On a project's page a card's Preview renders the full prompt for a task picked once for the page.
 */
export function PromptsSettings({ level }: { level: PromptLevel }) {
  const orgSlug = useOrgSlug();
  const { data, error, refetch } = usePrompts(level);
  const organization = useAuth((s) => currentMembership(s)?.name) ?? "the organization";
  const projectId = useAuth((s) => s.currentProjectId);
  const project = useAuth((s) => currentProject(s)?.name) ?? "this project";
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const { available: localSessions } = useLocalSessions();
  const [previewTask, setPreviewTask] = useState<PreviewTask | null>(null);
  const applyOffer = useApplyToRunningOffer();
  const [previewing, setPreviewing] = useState<{ view: PromptTemplateView; draft: string | undefined } | null>(null);

  if (!data) return <ViewStatus error={error} retry={() => void refetch()} what="the prompts" />;
  const editable = data.some((view) => view.canEdit);
  const projectLevel = level === "PROJECT";

  return (
    <section aria-labelledby={`prompts-${level}`} className="max-w-[1120px] space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0 max-w-3xl space-y-1.5">
          <h3 id={`prompts-${level}`} className="text-xl font-semibold text-gray-900">
            Prompts
          </h3>
          <p className="text-sm text-gray-600">
            {projectLevel ? (
              <>
                What the agent is told in each phase of {project}, and the rules every code session of it follows. A prompt not set
                here follows {organization}'s, else the one built into Cruise.
              </>
            ) : (
              <>
                The default for every project of {organization}: what the agent is told in each phase, and the rules every code
                session follows. A project that sets its own prompt (its Settings → Prompts) uses that instead; Reset here brings
                back the built-in one.
              </>
            )}
          </p>
          <p className="text-sm text-gray-600">
            The portal adds what each run needs itself. The task's context, the earlier documents, where the phase's document goes
            and what to do with it, the commit rule, and Implement's steps and pull request come in through the placeholders marked{" "}
            <strong className="font-semibold">*</strong>: each stays in the text exactly once, so none can be removed. Implement's
            pull-request title rule, its no-reviewers rule and the outcomes a session must end with (DONE) are added after the
            text, as are the repository's guidelines and the scope rule. A change applies from the next session; one already
            running keeps its prompt.
          </p>
        </div>
        {projectLevel && manager && (
          <Link
            to={orgPath(orgSlug, "settings", `section=${ORG_SECTION.prompts}`)}
            className="inline-flex items-center gap-2 h-9 px-3.5 rounded-lg border border-gray-300 bg-surface text-sm font-medium text-gray-700 hover:bg-gray-50 whitespace-nowrap"
          >
            Organization's prompts
            <ArrowUpRight className="w-4 h-4 text-gray-500" aria-hidden="true" />
          </Link>
        )}
      </div>

      {!localSessions && (
        <p className="flex items-start gap-2 rounded-lg border border-blue-200 bg-blue-50 px-4 py-3 text-sm text-blue-800">
          <Info className="mt-0.5 h-4 w-4 flex-shrink-0" aria-hidden="true" />
          {organization}'s phases run on its own agents, which follow their own instructions: these prompts apply to sessions on
          Cruise's servers.
        </p>
      )}
      {!editable && (
        <p className="text-sm text-gray-500">
          Read-only: {projectLevel ? "the organization's managers and this project's leads edit the prompts." : "the organization's managers edit them."}
        </p>
      )}

      {data.map((view) => (
        <PromptCard
          key={view.key}
          view={view}
          level={level}
          draftId={`${level}:${projectLevel ? (projectId ?? "") : "org"}:${view.key}`}
          organization={organization}
          onChanged={() => void applyOffer.offer(view.key, level)}
          onPreview={projectLevel ? (draft) => setPreviewing({ view, draft }) : undefined}
        />
      ))}

      {applyOffer.dialog}

      {previewing && (
        <PromptPreviewModal
          promptKey={previewing.view.key}
          title={previewing.view.title}
          draft={previewing.draft}
          task={previewTask}
          onTask={setPreviewTask}
          onClose={() => setPreviewing(null)}
        />
      )}
    </section>
  );
}
