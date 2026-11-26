import type { Command } from "commander";
import { currentOrganization } from "../api/projects.js";
import type { OrganizationSummary, UserResponse } from "../api/types.js";
import { createContext, printJson, type GlobalOptions } from "../context.js";
import { renderTable } from "../render/table.js";
import { sanitize } from "../watch/sanitize.js";

export function registerOrgs(program: Command): void {
  program
    .command("orgs")
    .description("List your organizations and how many projects you can open in each; the one the commands work in is marked")
    .action(async (_flags: unknown, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const user = await ctx.client.request<UserResponse>("GET", "/api/auth/me");
      const organizations = user.organizations ?? [];
      if (ctx.json) {
        printJson(ctx, organizations);
        return;
      }
      if (organizations.length === 0) {
        ctx.out("You belong to no organization.");
        return;
      }
      const current = currentOrganization(user);
      ctx.out(
        sanitize(
          renderTable<OrganizationSummary>(
            [
              { header: "", value: (o) => (o.id === current?.id ? "*" : "") },
              { header: "SLUG", value: (o) => o.slug },
              { header: "NAME", value: (o) => o.name },
              { header: "ROLE", value: (o) => (o.manager ? "Manager" : "") },
              { header: "STATUS", value: (o) => (o.status === "ACTIVE" ? "" : o.status) },
              { header: "PROJECTS", value: (o) => String(o.projects.length) },
            ],
            organizations,
          ),
        ),
      );
    });
}
