import { randomBytes } from "node:crypto";
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { ApiClient } from "../api/http.js";
import type { AuthResponse, UserResponse } from "../api/types.js";
import type { TokenStore } from "../config/credentials.js";
import { CliError } from "../errors.js";

export interface LoginOptions {
  server: string;
  store: TokenStore;
  noBrowser: boolean;
  timeoutMs: number;
  verbose?: boolean;
  /** `CRUISE_TOKEN`, when set: it wins over saved credentials, so the user is warned. */
  envToken?: string;
}

export interface LoginDeps {
  openBrowser: (url: string) => Promise<boolean>;
  fetchImpl?: typeof fetch;
  out: (line: string) => void;
}

export interface LoginResult {
  email: string;
  roles: string[];
}

export interface Loopback {
  port: number;
  /**
   * Settles when a callback with the right state was handled: the sign-in result, or why it failed.
   * An explicit `close()` before that happens leaves `done` pending forever.
   */
  done: Promise<LoginResult>;
  close(): void;
}

/** 32 random bytes, base64url: matches the UI's `state` validation (16-128 of [A-Za-z0-9_-]). */
export function newState(): string {
  return randomBytes(32).toString("base64url");
}

function escapeHtml(text: string): string {
  return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

function page(message: string): string {
  return (
    '<!doctype html><meta charset="utf-8"><title>Cruise CLI</title>' +
    '<body style="font-family:system-ui,sans-serif;margin:3rem;color:#222"><h1 style="font-size:1.25rem">Cruise CLI</h1>' +
    `<p>${escapeHtml(message)}</p></body>`
  );
}

const HTML_HEADERS = { "Content-Type": "text/html; charset=utf-8", "Referrer-Policy": "no-referrer" };
const TEXT_HEADERS = { "Content-Type": "text/plain; charset=utf-8", "Referrer-Policy": "no-referrer" };

/** The `error` codes the portal's sign-in UI redirects back with, mapped to text a terminal user can act on. An unlisted code is shown as is. */
const ERROR_REASONS: Record<string, string> = {
  no_email: "Google account has no email",
  domain_not_allowed: "this account's email domain is not allowed on this portal",
  disabled: "the account is disabled",
  sign_in_failed: "Google sign-in was cancelled or failed",
  no_code: "no code received",
};

/** The longest reason taken from the URL: a sentence, not a page. */
const MAX_REASON_LENGTH = 300;

/** Node's `setTimeout` takes a 32-bit signed delay; anything bigger fires almost immediately with a warning. */
const MAX_TIMEOUT_MS = 2 ** 31 - 1;

/**
 * The listener the browser comes back to. The UI redirects to http://127.0.0.1:<port>/callback?code=…&state=…;
 * `complete` turns the one-time code into a signed-in session and its result is shown in the browser tab.
 * Anything taken from the URL (the error reason) is escaped before it is shown; no-referrer keeps the code
 * out of any outbound request the page might make.
 */
export function startLoopback(state: string, timeoutMs: number, complete: (code: string) => Promise<LoginResult>): Promise<Loopback> {
  return new Promise((resolveStart, rejectStart) => {
    let settle!: { resolve: (result: LoginResult) => void; reject: (error: Error) => void };
    const done = new Promise<LoginResult>((resolve, reject) => {
      settle = { resolve, reject };
    });
    let timer: NodeJS.Timeout | undefined;
    // Only one exchange runs at a time; a second valid callback while one is in flight is told to wait
    // instead of spending the one-time code twice.
    let busy = false;
    const handle = async (req: IncomingMessage, res: ServerResponse): Promise<void> => {
      let url: URL;
      try {
        url = new URL(req.url ?? "/", "http://127.0.0.1");
      } catch {
        res.writeHead(400, TEXT_HEADERS).end("Bad request");
        return;
      }
      if (url.pathname !== "/callback") {
        res.writeHead(404, TEXT_HEADERS).end("Not found");
        return;
      }
      if (url.searchParams.get("state") !== state) {
        res.writeHead(400, TEXT_HEADERS).end("State mismatch");
        return;
      }
      // The browser is back: the exchange below has its own 30 s fetch timeout, so the loopback's own
      // deadline no longer applies, even if `complete` runs long.
      clearTimeout(timer);
      const error = url.searchParams.get("error");
      const code = url.searchParams.get("code");
      if (error || !code) {
        // The portal's sign-in screen sends the reason in its own words when it has them (the domains it lets in, say): they
        // win over this listener's generic text, which stays for portals that send none. Escaped like everything else.
        const told = url.searchParams.get("message")?.trim().slice(0, MAX_REASON_LENGTH);
        const reason = error ? told || (ERROR_REASONS[error] ?? error) : "no code received";
        const message = `Sign-in failed: ${reason}`;
        res.writeHead(200, HTML_HEADERS).end(page(message));
        settle.reject(new CliError(message));
        return;
      }
      if (busy) {
        res.writeHead(200, HTML_HEADERS).end(page("Sign-in already in progress."));
        return;
      }
      busy = true;
      try {
        const result = await complete(code);
        res.writeHead(200, HTML_HEADERS).end(page(`Signed in as ${result.email}. You can close this tab and return to the terminal.`));
        settle.resolve(result);
      } catch (failure) {
        const message = failure instanceof Error ? failure.message : String(failure);
        res.writeHead(200, HTML_HEADERS).end(page(`Sign-in failed: ${message}`));
        settle.reject(failure instanceof CliError ? failure : new CliError(message));
      } finally {
        busy = false;
      }
    };
    // Anything `handle` doesn't catch on its own must not take the whole process down with it.
    const server: Server = createServer((req, res) => {
      void handle(req, res).catch(() => {
        if (!res.headersSent) res.writeHead(500, TEXT_HEADERS);
        res.end();
      });
    });
    // The window opens once the listener is up, so a failed listen leaves no timer holding the process.
    const close = () => {
      clearTimeout(timer);
      server.close();
      server.closeAllConnections();
    };
    done.then(close, close);
    server.once("error", (error) => rejectStart(new CliError(`Cannot listen on 127.0.0.1: ${error.message}`)));
    server.listen(0, "127.0.0.1", () => {
      timer = setTimeout(
        () => settle.reject(new CliError("Timed out waiting for the browser sign-in.")),
        Math.min(timeoutMs, MAX_TIMEOUT_MS),
      );
      resolveStart({ port: (server.address() as AddressInfo).port, done, close });
    });
  });
}

/** `cruise login`: loopback listener, browser, code exchange, `/me`, saved credentials. */
export async function runLogin(options: LoginOptions, deps: LoginDeps): Promise<LoginResult> {
  const { server, store } = options;
  if (options.envToken) deps.out("Warning: CRUISE_TOKEN is set and takes precedence over saved credentials.");
  const state = newState();
  const client = new ApiClient({ server, store, fetchImpl: deps.fetchImpl, verbose: options.verbose });
  const complete = async (code: string): Promise<LoginResult> => {
    let tokens: AuthResponse;
    try {
      tokens = await client.request<AuthResponse>("POST", "/api/auth/oauth2/exchange", { query: { code }, auth: false });
    } catch (error) {
      if (error instanceof CliError && error.status === 401) {
        throw new CliError("The sign-in code was already used or has expired. Run `cruise login` again.", 1, 401);
      }
      if (error instanceof CliError && error.status === 429) {
        throw new CliError("The portal is rate-limiting sign-ins; wait a minute and run `cruise login` again.", 1, 429);
      }
      throw error;
    }
    const me = await client.request<UserResponse>("GET", "/api/auth/me", { token: tokens.accessToken });
    await store.set(server, { accessToken: tokens.accessToken, refreshToken: tokens.refreshToken, email: me.email });
    return { email: me.email, roles: me.roles };
  };
  const loopback = await startLoopback(state, options.timeoutMs, complete);
  try {
    const url = `${server}/cli/login?port=${loopback.port}&state=${state}`;
    if (options.noBrowser) {
      deps.out(`Open this URL to sign in to ${server}: ${url}`);
    } else {
      deps.out(`Opening your browser to sign in to ${server}...`);
      deps.out(`If it does not open, visit: ${url}`);
      if (!(await deps.openBrowser(url))) deps.out("Could not open a browser; use the URL above.");
    }
    return await loopback.done;
  } finally {
    loopback.close();
  }
}
