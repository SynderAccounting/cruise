import type { Command } from "commander";
import { normalizeKey, phaseGroups, qaStatus, queuePosition, requireTask } from "../api/delivery.js";
import { currentOrganization, currentProject } from "../api/projects.js";
import type { DeliveryTaskResponse, UserResponse } from "../api/types.js";
import { createContext, printJson, type Context, type GlobalOptions } from "../context.js";
import { isQaPhase } from "../delivery/rules.js";
import { renderTaskCard, type CardExtras } from "../render/task.js";
import { sanitize } from "../watch/sanitize.js";

export function registerStatus(program: Command): void {
  program
    .command("status")
    .description("Show one task: phase, status, pipeline, repos and PR info; the QA environment in the QA phases")
    .argument("<KEY>", "Jira issue key, e.g. ACME-2291")
    .action(async (rawKey: string, _flags: unknown, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const task = await requireTask(ctx.client, normalizeKey(rawKey));
      if (ctx.json) {
        printJson(ctx, task);
        return;
      }
      // Jira's summary, the QA app's answers and the portal's problem lines are text from elsewhere.
      ctx.out(sanitize(renderTaskCard(task, ctx.server, ctx.client.portalNow(), await extras(ctx, task))));
    });
}

/**
 * What the card shows beside the task: the QA environment panel in the QA phases, whose failure to load is shown in its
 * place, the place in the queue, the project the task was read in, which its link names, and the phases that project has,
 * which the pipeline lists. A place, a project or the phases that cannot be read are left out — the pipeline then lists
 * every phase.
 */
async function extras(ctx: Context, task: DeliveryTaskResponse): Promise<CardExtras> {
  const [qa, place, me, stages] = await Promise.all([
    isQaPhase(task.phase) ? qaStatus(ctx.client, task.id).catch((error: unknown) => ({ error: (error as Error).message })) : undefined,
    task.queued ? queuePosition(ctx.client, task.id).catch(() => null) : undefined,
    // Asked the same way as the task, so it names the project the task was found in.
    ctx.client.request<UserResponse>("GET", "/api/auth/me").catch(() => undefined),
    phaseGroups(ctx.client).catch(() => undefined),
  ]);
  return {
    qa,
    queuePosition: place,
    projectKey: me ? currentProject(me)?.key : undefined,
    // A project is addressed under its organization.
    orgSlug: me ? (me.organization?.slug ?? currentOrganization(me)?.slug) : undefined,
    phases: Array.isArray(stages) ? stages.flatMap((stage) => stage.phases) : undefined,
  };
}
