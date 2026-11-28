/**
 * The Cruise CLI signs in through the browser: it opens /cli/login?port=<loopback port>&state=<nonce>, this
 * module remembers both for the trip to Google, and the OAuth2 callback page hands the one-time code back to
 * http://127.0.0.1:<port>/callback instead of exchanging it itself. sessionStorage is per tab and survives the
 * cross-origin redirects, so a sign-in started by the CLI never leaks into another tab's normal login.
 */
const STORAGE_KEY = "cruise-cli-login";
const TTL_MS = 10 * 60 * 1000;

export interface CliLogin {
  port: string;
  state: string;
}

interface StoredCliLogin extends CliLogin {
  at: number;
}

export function isValidPort(value: string | null): value is string {
  if (!value || !/^\d{1,5}$/.test(value)) return false;
  const port = Number(value);
  return port >= 1024 && port <= 65535;
}

export function isValidState(value: string | null): value is string {
  return !!value && /^[A-Za-z0-9_-]{16,128}$/.test(value);
}

export function saveCliLogin(port: string, state: string): void {
  const record: StoredCliLogin = { port, state, at: Date.now() };
  try {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(record));
  } catch {
    // Storage blocked: the browser sign-in still works, the CLI times out and says so.
  }
}

/** Reads and removes the pending CLI login; null when there is none, it is malformed, or it is older than TTL. */
export function takeCliLogin(now: number = Date.now()): CliLogin | null {
  return readCliLogin(now, true);
}

/** Reads the pending CLI login and leaves it in place; null as [takeCliLogin] would answer. */
export function peekCliLogin(now: number = Date.now()): CliLogin | null {
  return readCliLogin(now, false);
}

function readCliLogin(now: number, remove: boolean): CliLogin | null {
  let raw: string | null = null;
  try {
    raw = sessionStorage.getItem(STORAGE_KEY);
    if (remove) sessionStorage.removeItem(STORAGE_KEY);
  } catch {
    return null;
  }
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as Partial<StoredCliLogin>;
    if (typeof parsed.at !== "number" || now - parsed.at > TTL_MS) return null;
    const port = typeof parsed.port === "string" ? parsed.port : null;
    const state = typeof parsed.state === "string" ? parsed.state : null;
    if (!isValidPort(port) || !isValidState(state)) return null;
    return { port, state };
  } catch {
    return null;
  }
}

/** Only ever the loopback host: the SPA never takes a redirect target from anybody. */
export function loopbackUrl(port: string, params: Record<string, string>): string {
  if (!isValidPort(port)) throw new Error("Invalid loopback port");
  return `http://127.0.0.1:${port}/callback?${new URLSearchParams(params).toString()}`;
}
