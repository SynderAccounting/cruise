import type { Command } from "commander";
import { availableRepos, createCruiseTask } from "../api/delivery.js";
import { createContext, printJson, type GlobalOptions } from "../context.js";

interface NewFlags {
  description?: string;
  repo?: string[];
  type: string;
  devTested?: boolean;
  start?: boolean;
}

/**
 * `cruise new`: a task made in Cruise, with no Jira issue behind it — the New task form of the Delivery page.
 * Its repositories are named with --repo. None named, a project with one repository gives it that one; with several, the
 * task waits for them — `cruise run --repo` or its card sets them — and does not start.
 */
export function registerNew(program: Command): void {
  program
    .command("new")
    .description("Make a task in Cruise, with no Jira issue behind it: a title, its text and its repositories")
    .argument("<title>", "What should be built or fixed")
    .option("-d, --description <text>", "The task's text: context, acceptance criteria, links")
    .option("-r, --repo <repo...>", "A repository of the project it works in; several may follow. Optional: set them later if unsure")
    .option("-t, --type <type>", "Task, Story or Bug: picks its phases", "Task")
    .option("--dev-tested", "Tested by the developer: the task gets no QA phases")
    .option("--start", "Start its first phase at once")
    .action(async (title: string, flags: NewFlags, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const task = await createCruiseTask(ctx.client, {
        title,
        description: flags.description,
        issueType: flags.type,
        repos: flags.repo ?? [],
        devTested: Boolean(flags.devTested),
        start: Boolean(flags.start),
      });
      if (ctx.json) {
        printJson(ctx, task);
        return;
      }
      // What the server gave it: the ones named, the project's only one, or none yet.
      const repos = (task.repoTargets ?? []).map((t) => t.repo);
      if (repos.length === 0) {
        const available = await availableRepos(ctx.client);
        ctx.out(`Made ${task.issueKey} — "${task.summary ?? title}", with no repositories yet${flags.start ? "; it did not start" : ""}.`);
        ctx.out(
          available.length
            ? `Start it with \`cruise run ${task.issueKey} --repo <name>\` (${available.join(", ")}), or pick them on its card.`
            : "The project has no repositories yet: add them in Project settings → Repositories.",
        );
        return;
      }
      const started = flags.start ? (task.phaseStatus === "RUNNING" ? `; ${task.phase} started` : `; ${task.phase} did not start`) : "";
      ctx.out(`Made ${task.issueKey} — "${task.summary ?? title}" in ${repos.join(", ")}${started}.`);
      ctx.out(flags.start ? `Follow it with \`cruise watch ${task.issueKey}\`.` : `Start it with \`cruise run ${task.issueKey}\`.`);
    });
}
