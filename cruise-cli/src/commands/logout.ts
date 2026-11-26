import type { Command } from "commander";
import { createContext, type GlobalOptions } from "../context.js";

export function registerLogout(program: Command): void {
  program
    .command("logout")
    .description("End the session on the server and forget the stored tokens")
    .action(async (_flags: unknown, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      // The session ends on the server too: a copy of the refresh token renews nothing afterwards. A portal that cannot be
      // reached, or one from before it could, leaves the tokens forgotten here all the same.
      const stored = await ctx.store.get(ctx.server);
      if (stored?.refreshToken) {
        try {
          await ctx.client.request("POST", "/api/auth/logout", { auth: false, body: { refreshToken: stored.refreshToken }, timeoutMs: 10_000 });
        } catch (error) {
          ctx.err(`${ctx.server} did not confirm the sign-out (${error instanceof Error ? error.message : String(error)}); the tokens are forgotten here.`);
        }
      }
      await ctx.store.remove(ctx.server);
      await ctx.store.clearCurrent(ctx.server);
      ctx.out(`Logged out of ${ctx.server}`);
    });
}
