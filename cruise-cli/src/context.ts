import { ApiClient } from "./api/http.js";
import { CliError } from "./errors.js";
import { CredentialsStore, credentialsPath, resolveServer, type Env } from "./config/credentials.js";
import { sanitize } from "./watch/sanitize.js";

/** The program's global flags, as commander hands them to a subcommand through optsWithGlobals(). */
export type GlobalOptions = {
  url?: string;
  project?: string;
  org?: string;
  json?: boolean;
  verbose?: boolean;
};

export interface Context {
  server: string;
  /**
   * The project the commands work in — `--project`, else `CRUISE_PROJECT` — by its key or id (without any `org/` in front),
   * sent on every call; unset, the portal picks the one the person opened last.
   */
  project?: string;
  /** The organization the project is in, by slug or id, sent on every call: `--org`, else the `org/` of the project, else `CRUISE_ORG`. */
  org?: string;
  store: CredentialsStore;
  envToken?: string;
  json: boolean;
  verbose: boolean;
  client: ApiClient;
  /**
   * A line on stdout. Both `out` and `err` print it without escape sequences or control characters other than tab and
   * newline: what a command prints may carry the portal's text, and none of it may drive the terminal.
   */
  out: (text: string) => void;
  /** A line on stderr: what a command says beside its result, such as a confirmation's summary or a warning. */
  err: (text: string) => void;
}

export async function createContext(options: GlobalOptions, env: Env = process.env): Promise<Context> {
  const store = new CredentialsStore(credentialsPath(env));
  const server = await resolveServer(options.url, env, store);
  const envToken = env.CRUISE_TOKEN || undefined;
  const named = options.project?.trim() || env.CRUISE_PROJECT?.trim() || undefined;
  const { org: projectOrg, project } = splitProject(named);
  const flagOrg = options.org?.trim() || undefined;
  // Two flags can contradict each other; CRUISE_PROJECT only sets a default, so --org wins over its org/. An id on one
  // side and a slug on the other cannot be compared here: the portal decides.
  const fromFlag = Boolean(options.project?.trim());
  if (fromFlag && flagOrg && projectOrg && flagOrg.toLowerCase() !== projectOrg.toLowerCase() && looksLikeUuid(flagOrg) === looksLikeUuid(projectOrg)) {
    throw new CliError("--org and --project name different organizations");
  }
  // The organization in front of the project is the more specific word than CRUISE_ORG, which only sets a default.
  const org = flagOrg ?? projectOrg ?? (env.CRUISE_ORG?.trim() || undefined);
  const verbose = Boolean(options.verbose);
  const client = new ApiClient({ server, store, envToken, project, org, verbose });
  return {
    server,
    project,
    org,
    store,
    envToken,
    json: Boolean(options.json),
    verbose,
    client,
    out: (text) => process.stdout.write(`${sanitize(text)}\n`),
    err: (text) => process.stderr.write(`${sanitize(text)}\n`),
  };
}

/** DEL and the C1 control characters: JSON escapes the C0 ones and leaves these raw. */
const RAW_IN_JSON = /[\u007f-\u009f]/g;

/**
 * `--json`: exactly one pretty-printed document on stdout. The control characters JSON leaves raw are escaped too, so
 * the document drives no terminal and still parses to the portal's answer.
 */
export function printJson(ctx: Context, value: unknown): void {
  const escape = (control: string) => `\\u${control.charCodeAt(0).toString(16).padStart(4, "0")}`;
  ctx.out(JSON.stringify(value, null, 2).replace(RAW_IN_JSON, escape));
}

/** `org/key` names the organization before the last `/`; a plain key or id names none. */
function splitProject(named: string | undefined): { org?: string; project?: string } {
  if (!named) return {};
  const slash = named.lastIndexOf("/");
  if (slash < 0) return { project: named };
  return { org: named.slice(0, slash).trim() || undefined, project: named.slice(slash + 1).trim() || undefined };
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function looksLikeUuid(value: string): boolean {
  return UUID.test(value);
}
