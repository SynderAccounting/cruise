import { chmod, mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { CliError } from "../errors.js";

export type Env = Record<string, string | undefined>;

export interface ServerCredentials {
  accessToken: string;
  refreshToken: string;
  email: string;
}

export interface CredentialsFile {
  currentServer?: string;
  servers: Record<string, ServerCredentials>;
}

/**
 * What the HTTP client needs from the store: the tokens of one server, nothing about which server is the default.
 * It calls `set` after every token refresh and `remove` when a refresh fails, so neither doubles as login or logout.
 * CredentialsStore satisfies it; tests use an in-memory one.
 */
export interface TokenStore {
  get(server: string): Promise<ServerCredentials | undefined>;
  set(server: string, credentials: ServerCredentials): Promise<void>;
  remove(server: string): Promise<void>;
}

/** `$CRUISE_CONFIG_DIR`, else `$XDG_CONFIG_HOME/cruise`, else `~/.config/cruise`. */
export function credentialsPath(env: Env = process.env): string {
  const dir =
    env.CRUISE_CONFIG_DIR || (env.XDG_CONFIG_HOME ? join(env.XDG_CONFIG_HOME, "cruise") : join(homedir(), ".config", "cruise"));
  return join(dir, "credentials.json");
}

/** The portal's public URL without a trailing slash: the origin plus any path prefix; query and fragment are dropped. */
export function normalizeServerUrl(raw: string): string {
  const trimmed = raw.trim();
  const invalid = () => new CliError(`Invalid server URL "${trimmed}": use http(s)://host[:port]`);
  let url: URL;
  try {
    url = new URL(trimmed);
  } catch {
    throw invalid();
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") throw invalid();
  return url.origin + url.pathname.replace(/\/+$/, "");
}

/** A non-null, non-array object: the only shape the file itself and its `servers` map may have. */
function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** A `servers` entry must carry the three string fields the rest of the store assumes are there. */
function isServerCredentials(value: unknown): value is ServerCredentials {
  return (
    isPlainObject(value) &&
    typeof value.accessToken === "string" &&
    typeof value.refreshToken === "string" &&
    typeof value.email === "string"
  );
}

/**
 * One JSON file with the tokens of every server a developer is signed in to, plus `currentServer`, the default for
 * commands that name no server. `set`/`remove` touch tokens only; `setCurrent`/`clearCurrent` belong to login/logout.
 */
export class CredentialsStore implements TokenStore {
  constructor(private readonly path: string) {}

  async load(): Promise<CredentialsFile> {
    let text: string;
    try {
      text = await readFile(this.path, "utf8");
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === "ENOENT") return { servers: {} };
      throw new CliError(`Cannot read ${this.path}: ${(error as Error).message}`);
    }
    let parsed: unknown;
    try {
      parsed = JSON.parse(text);
    } catch (error) {
      throw this.parseError((error as Error).message);
    }
    if (!isPlainObject(parsed)) throw this.parseError("expected a JSON object");
    const { currentServer, servers } = parsed;
    if (servers !== undefined) {
      if (!isPlainObject(servers)) throw this.parseError('"servers" must be an object');
      for (const record of Object.values(servers)) {
        if (!isServerCredentials(record)) throw this.parseError("malformed server record");
      }
    }
    if (currentServer !== undefined && typeof currentServer !== "string") throw this.parseError('"currentServer" must be a string');
    return { currentServer, servers: (servers ?? {}) as Record<string, ServerCredentials> };
  }

  private parseError(reason: string): CliError {
    return new CliError(`Cannot parse ${this.path}: ${reason}. Delete it and run \`cruise login\`.`);
  }

  /** Private directory and file; written to a temp file and renamed so a crash never leaves a half-written file. */
  async save(file: CredentialsFile): Promise<void> {
    const tmp = `${this.path}.${process.pid}.tmp`;
    try {
      await mkdir(dirname(this.path), { recursive: true, mode: 0o700 });
      await writeFile(tmp, `${JSON.stringify(file, null, 2)}\n`, { mode: 0o600 });
      // writeFile's mode is masked by the umask and ignored when the file exists: this covers an owner-bit umask
      // and a stale temp file left by an earlier run with the same pid.
      await chmod(tmp, 0o600);
      await rename(tmp, this.path);
    } catch (error) {
      await rm(tmp, { force: true }).catch(() => undefined);
      throw new CliError(`Cannot write ${this.path}: ${(error as Error).message}`);
    }
  }

  async get(server: string): Promise<ServerCredentials | undefined> {
    return (await this.load()).servers[server];
  }

  /** Stores or refreshes a server's tokens; which server is the default is `setCurrent`'s business. */
  async set(server: string, credentials: ServerCredentials): Promise<void> {
    const file = await this.load();
    file.servers[server] = credentials;
    await this.save(file);
  }

  /** Forgets a server's tokens and keeps the default pointer; writes nothing when the server was never stored. */
  async remove(server: string): Promise<void> {
    const file = await this.load();
    if (!Object.hasOwn(file.servers, server)) return;
    delete file.servers[server];
    await this.save(file);
  }

  async currentServer(): Promise<string | undefined> {
    return (await this.load()).currentServer;
  }

  /** `cruise login` makes the server the default for later commands; token refreshes never move it. */
  async setCurrent(server: string): Promise<void> {
    const file = await this.load();
    file.currentServer = server;
    await this.save(file);
  }

  /** `cruise logout`: forget the default only when it pointed at this server. */
  async clearCurrent(server: string): Promise<void> {
    const file = await this.load();
    if (file.currentServer !== server) return;
    delete file.currentServer;
    await this.save(file);
  }
}

/** What a command says when nothing names the portal: the CLI knows no address of its own. */
export const NO_SERVER =
  "No portal address. Sign in with `cruise --url <portal> login` (the address you open the portal at), or set CRUISE_URL.";

/** The server a command talks to: `--url`, then `CRUISE_URL`, then the last login. No address is assumed. */
export async function resolveServer(urlFlag: string | undefined, env: Env, store: CredentialsStore): Promise<string> {
  const raw = urlFlag?.trim() || env.CRUISE_URL?.trim() || (await store.currentServer());
  if (!raw) throw new CliError(NO_SERVER);
  return normalizeServerUrl(raw);
}
