import { Command } from "commander";
import { createRequire } from "node:module";
import { registerApprove } from "./commands/approve.js";
import { registerBugfix } from "./commands/bugfix.js";
import { registerBugs } from "./commands/bugs.js";
import { registerChanges } from "./commands/changes.js";
import { registerLog } from "./commands/log.js";
import { registerLogin } from "./commands/login.js";
import { registerLogout } from "./commands/logout.js";
import { registerMerge } from "./commands/merge.js";
import { registerOrgs } from "./commands/orgs.js";
import { registerNew } from "./commands/new.js";
import { registerRework } from "./commands/rework.js";
import { registerRun } from "./commands/run.js";
import { registerSettings } from "./commands/settings.js";
import { registerStartQa } from "./commands/startQa.js";
import { registerStatus } from "./commands/status.js";
import { registerStop } from "./commands/stop.js";
import { registerTasks } from "./commands/tasks.js";
import { registerWatch } from "./commands/watch.js";
import { registerWhoami } from "./commands/whoami.js";

const { version } = createRequire(import.meta.url)("../package.json") as { version: string };

export function buildProgram(): Command {
  const program = new Command("cruise")
    .description("Command-line client for the Cruise portal")
    .version(version)
    .option("--url <url>", "portal URL (default: CRUISE_URL, else the last login)")
    .option("--org <slug|id>", "the organization to work in (default: CRUISE_ORG, else the project's organization)")
    .option("--project <key>", "the project to work in, as <key> or <org>/<key> (default: CRUISE_PROJECT, else the one you opened last in the portal)")
    .option("--json", "print raw JSON instead of tables")
    .option("--verbose", "trace HTTP calls on stderr")
    .showHelpAfterError("(add --help for usage)")
    .addHelpText(
      "after",
      `
Examples:
  cruise tasks --all --phase review
  cruise run ACME-2291 --repo core
  cruise watch ACME-2291 --no-log
  cruise approve ACME-2291 --run-next --watch
  cruise changes ACME-2291 -m "Handle the empty list"
  cruise rework ACME-2291 --from PLAN
  cruise start-qa ACME-2291 --auto
  cruise merge ACME-2291 --repo core
  cruise bugfix retry ACME-2291 ACME-2300
  cruise log ACME-2291 --list
  cruise settings ACME-2291 --history
  cruise status ACME-2291 --json | jq .phase
  cruise --project qa-automation tasks --all
  cruise --project acme/qa-automation tasks --all
  cruise orgs
  cruise --url https://cruise.example.com login
`,
    );
  registerLogin(program);
  registerLogout(program);
  registerWhoami(program);
  registerOrgs(program);
  registerTasks(program);
  registerStatus(program);
  registerSettings(program);
  registerNew(program);
  registerRun(program);
  registerWatch(program);
  registerApprove(program);
  registerStop(program);
  registerChanges(program);
  registerRework(program);
  registerStartQa(program);
  registerMerge(program);
  registerBugs(program);
  registerBugfix(program);
  registerLog(program);
  return program;
}
