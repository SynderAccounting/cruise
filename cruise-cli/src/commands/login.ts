import type { Command } from "commander";
import { runLogin } from "../auth/login.js";
import { openBrowser } from "../auth/openBrowser.js";
import { createContext, type GlobalOptions } from "../context.js";
import { CliError } from "../errors.js";

type LoginFlags = {
  browser: boolean;
  timeout: string;
};

export function registerLogin(program: Command): void {
  program
    .command("login")
    .description("Sign in through the browser and store tokens locally")
    .option("--no-browser", "print the sign-in URL instead of opening a browser")
    .option("--timeout <seconds>", "how long to wait for the browser, in seconds", "600")
    .action(async (flags: LoginFlags, command: Command) => {
      const ctx = await createContext(command.optsWithGlobals<GlobalOptions>());
      const timeoutMs = Number(flags.timeout) * 1000;
      if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) throw new CliError("--timeout must be a positive number of seconds");
      const result = await runLogin(
        { server: ctx.server, store: ctx.store, noBrowser: !flags.browser, timeoutMs, verbose: ctx.verbose, envToken: ctx.envToken },
        { openBrowser, out: ctx.out },
      );
      await ctx.store.setCurrent(ctx.server);
      ctx.out(`Logged in to ${ctx.server} as ${result.email} (${result.roles.join(", ")})`);
    });
}
