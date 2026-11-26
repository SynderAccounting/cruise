import type { Command } from "commander";
import { currentOrganization, currentProject, organizationNamed, organizationsHolding, projectNamed } from "../api/projects.js";
import type { SystemInfoResponse, UserResponse } from "../api/types.js";
import { createContext, printJson, type GlobalOptions } from "../context.js";
import { CliError } from "../errors.js";
import { formatUtc } from "../render/time.js";

export function registerWhoami(program: Command): void {
  program
    .command("whoami")
    .description("Show the signed-in user, the project the commands work in, and the server")
    .action(async (_flags: unknown, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const user = await ctx.client.request<UserResponse>("GET", "/api/auth/me");
      const info = await ctx.client.request<SystemInfoResponse>("GET", "/api/system/info");
      const refusal = ctx.project === undefined && ctx.org === undefined ? undefined : notYours(ctx.project, ctx.org, user);
      if (ctx.json) {
        printJson(ctx, { user, server: { url: ctx.server, info } });
      } else {
        ctx.out(`${user.email} (${user.roles.join(", ")})`);
        const organization = currentOrganization(user);
        const slug = user.organization?.slug ?? organization?.slug;
        const orgName = user.organization?.name ?? organization?.name;
        if (slug && !refusal) ctx.out(`organization ${orgName ?? slug} (${slug})`);
        // A portal older than organizations names no projects: nothing to say then.
        if (user.projects && !refusal) {
          const project = currentProject(user);
          ctx.out(project ? `project ${project.key} (${project.name})` : "project none: you can open no project");
        }
        const started = info.startedAt ? ` · started ${formatUtc(info.startedAt)}` : "";
        ctx.out(`server ${ctx.server} · version ${info.version ?? "dev"}${started}`);
      }
      if (refusal) throw new CliError(refusal);
    });
}

/**
 * Why [named] — `--project` or CRUISE_PROJECT, in [org] when one is named — will not do, when it is none of the person's projects; undefined when it
 * is, or when the portal is older than projects. The portal answers this request in a project of theirs all the same, so
 * only this says that every other command would be refused.
 */
function notYours(named: string | undefined, org: string | undefined, user: UserResponse): string | undefined {
  if (!user.projects && !user.organizations) return undefined;
  if (org !== undefined && user.organizations && !organizationNamed(user, org)) {
    return `Organization ${org} is not one of yours — other commands will be refused.`;
  }
  if (named !== undefined && org === undefined && organizationsHolding(user, named).length > 1) {
    return `Project ${named} is in several of your organizations — name one with --org or {org}/${named}`;
  }
  if (named === undefined || projectNamed(user, named, org)) return undefined;
  const answered = currentProject(user);
  const where = answered ? `the portal answered for ${answered.key}` : "you can open no project";
  return `Project ${org ? `${org}/${named}` : named} is not one of yours — other commands will be refused (${where}).`;
}
