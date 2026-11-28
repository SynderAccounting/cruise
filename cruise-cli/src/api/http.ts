import type { TokenStore } from "../config/credentials.js";
import { AuthRequiredError, CliError, PortalAnswerLostError, PortalGatewayError, PortalTimeoutError, outcomeUnknown } from "../errors.js";
import { expiresWithin } from "./jwt.js";
import type { AuthResponse } from "./types.js";

export type QueryValue = string | number | boolean | undefined | Array<string | number>;
export type Query = Record<string, QueryValue>;

export interface RequestOptions {
  query?: Query;
  body?: unknown;
  /** Send the stored bearer token and refresh it when refused. Off for the sign-in endpoints. */
  auth?: boolean;
  /** Use this bearer token for the one request; no store, no refresh. */
  token?: string;
  /** How long to wait for the answer, body included: 30 s, longer for the calls the portal answers only after slow work. */
  timeoutMs?: number;
}

export interface ApiClientOptions {
  server: string;
  store: TokenStore;
  /** `CRUISE_TOKEN`: used as is, never refreshed, never saved. */
  envToken?: string;
  /** The project every signed-in call works in (`X-Cruise-Project`), by its key or id; unset, the portal picks the person's last one. */
  project?: string;
  /** The organization the project is in (`X-Cruise-Org`), by its slug or id; unset, the portal finds the project among all the person's. */
  org?: string;
  verbose?: boolean;
  fetchImpl?: typeof fetch;
  now?: () => number;
  log?: (line: string) => void;
}

const REFRESH_AHEAD_MS = 30_000;
/**
 * A token refused within this long after its refresh means the session is gone; the pre-flight refresh also waits
 * this long before trying again. The rule assumes access tokens live well over a minute and a half (production:
 * one hour), so that wait never lets a token actually expire unrefreshed.
 */
const MIN_REFRESH_INTERVAL_MS = 60_000;
const TIMEOUT_MS = 30_000;
/** What to do about a refusal the portal marks with a `code`, appended to its message. */
const REFUSAL_HINTS: Record<string, string> = {
  AMBIGUOUS_PROJECT: "— name the organization: --org <slug> or --project <org>/<key>; `cruise orgs` lists them",
  NO_ORGANIZATION_ACCESS: "— `cruise orgs` lists yours",
  NO_PROJECT_ACCESS: "— `cruise orgs` lists your projects",
};

/**
 * The portal's REST API under a user JWT, with the same refresh rule the SPA follows: refresh shortly before
 * expiry, and once when a call is refused. A refusal within a minute of a refresh means the session is gone,
 * so the stored credentials are dropped and the command asks for `cruise login`.
 */
export class ApiClient {
  private readonly fetchImpl: typeof fetch;
  private readonly now: () => number;
  private readonly log: (line: string) => void;
  /** The token the last completed refresh produced, and when. */
  private lastRefresh?: { token: string; at: number };
  /** The refresh in flight, shared so parallel requests wait for one new token instead of each refreshing. */
  private refreshing?: Promise<string>;
  /** How far the portal's clock is ahead of the local one, from the `Date` header of the last answer that had one. */
  private clockOffset = 0;

  constructor(private readonly options: ApiClientOptions) {
    this.fetchImpl = options.fetchImpl ?? fetch;
    this.now = options.now ?? Date.now;
    this.log = options.log ?? ((line) => process.stderr.write(`${line}\n`));
  }

  get server(): string {
    return this.options.server;
  }

  /**
   * The time by the portal's clock, as near as the CLI can tell: the local clock, moved by how far it was off when the
   * last answer with a readable `Date` header arrived — to the second, the header's precision, and a little behind for
   * the time the answer took to arrive. Before any such answer, the local clock. Timestamps the portal wrote (a token's
   * expiry, a task's last activity) are compared with this, never with a local clock that may be minutes off.
   */
  portalNow(): number {
    return this.now() + this.clockOffset;
  }

  async request<T>(method: string, path: string, opts: RequestOptions = {}): Promise<T> {
    const url = this.url(path, opts.query);
    const timeoutMs = opts.timeoutMs ?? TIMEOUT_MS;
    const token = opts.token ?? (opts.auth === false ? undefined : await this.bearerToken());
    let response = await this.send(method, url, opts.body, token, timeoutMs);
    const canRefresh = opts.token === undefined && opts.auth !== false;
    if (canRefresh && this.isRefused(response)) {
      if (this.options.envToken) throw new CliError(`${this.server} refused CRUISE_TOKEN (${response.status}).`, 2, response.status);
      response = await this.send(method, url, opts.body, await this.tokenAfterRefusal(token), timeoutMs);
      if (this.isRefused(response)) {
        await this.options.store.remove(this.server);
        throw new AuthRequiredError(this.server);
      }
    }
    if (!response.ok) throw await this.toError(response, timeoutMs);
    return this.parse<T>(response, timeoutMs);
  }

  /**
   * A 401, or any redirect: a backend without the JSON entry point answers sign-in redirects instead of 401.
   * Status 0 is a browser's opaque-redirect artefact under `redirect: "manual"`; Node hands back the real 3xx,
   * so it is kept for completeness only.
   */
  private isRefused(response: Response): boolean {
    return response.status === 401 || response.status === 0 || (response.status >= 300 && response.status < 400);
  }

  private async bearerToken(): Promise<string> {
    if (this.options.envToken) return this.options.envToken;
    if (this.refreshing) return this.refreshing;
    const stored = await this.options.store.get(this.server);
    // A parallel request may have started the refresh while the store was being read; its token is the one to use.
    if (this.refreshing) return this.refreshing;
    if (!stored) throw new AuthRequiredError(this.server);
    if (!this.refreshedRecently() && expiresWithin(stored.accessToken, REFRESH_AHEAD_MS, this.portalNow())) return this.refresh();
    return stored.accessToken;
  }

  /**
   * After a refusal: when the store already holds a different access token, another caller refreshed meanwhile
   * and the refused one was merely stale, so the newer token is retried. A refusal of the token refreshed less
   * than a minute ago means the session is gone; any other refusal is renewed.
   */
  private async tokenAfterRefusal(refused: string | undefined): Promise<string> {
    if (this.refreshing) return this.refreshing;
    const stored = await this.options.store.get(this.server);
    if (stored && stored.accessToken !== refused) return stored.accessToken;
    if (this.refreshing) return this.refreshing;
    if (this.lastRefresh && this.refreshedRecently()) {
      // Refused within a minute of a refresh: a stale token gets the refreshed one; the refreshed one itself means the session is gone.
      return this.lastRefresh.token !== refused ? this.lastRefresh.token : this.sessionGone();
    }
    return this.refresh();
  }

  /**
   * One refresh at a time, shared by every caller that needs it. Only a completed refresh is recorded, so a
   * transient failure can be retried.
   */
  private refresh(): Promise<string> {
    if (this.refreshing) return this.refreshing;
    this.refreshing = this.doRefresh()
      .then((token) => {
        this.lastRefresh = { token, at: this.now() };
        return token;
      })
      .catch((error: unknown) => {
        // Whatever the refresh met, the call that needed it was not sent (or was refused): nothing happened there.
        if (!outcomeUnknown(error)) throw error;
        const unknown = error as CliError;
        throw new CliError(unknown.message, unknown.exitCode, unknown.status);
      })
      .finally(() => {
        this.refreshing = undefined;
      });
    return this.refreshing;
  }

  private refreshedRecently(): boolean {
    if (!this.lastRefresh) return false;
    const elapsed = this.now() - this.lastRefresh.at;
    // A clock set back after the refresh makes the interval negative; that is not "recent".
    return elapsed >= 0 && elapsed < MIN_REFRESH_INTERVAL_MS;
  }

  private async sessionGone(): Promise<never> {
    await this.options.store.remove(this.server);
    throw new AuthRequiredError(this.server);
  }

  /**
   * The refresh endpoint answering 400/401/403 means the refresh token itself was rejected: the session is gone.
   * Any other failure (a rate limit, a 5xx, a proxy's 502, a redirect) is not the token's fault, so the
   * credentials stay and the command reports the failure.
   */
  private async doRefresh(): Promise<string> {
    const stored = await this.options.store.get(this.server);
    if (!stored?.refreshToken) return this.sessionGone();
    const response = await this.send("POST", this.url("/api/auth/refresh"), { refreshToken: stored.refreshToken }, undefined, TIMEOUT_MS);
    if (response.status === 400 || response.status === 401 || response.status === 403) return this.sessionGone();
    if (!response.ok) throw await this.toError(response, TIMEOUT_MS, "token refresh failed");
    let tokens: Partial<AuthResponse> | undefined;
    try {
      tokens = await this.parse<Partial<AuthResponse> | undefined>(response, TIMEOUT_MS);
    } catch (error) {
      // An answer that never arrived whole is not a malformed one.
      if (error instanceof PortalTimeoutError || error instanceof PortalAnswerLostError) throw error;
      throw new CliError(`${response.status} token refresh failed: unexpected non-JSON response from ${this.server}`, 1, response.status);
    }
    if (typeof tokens?.accessToken !== "string" || typeof tokens?.refreshToken !== "string") {
      throw new CliError(`${response.status} token refresh failed: malformed response from ${this.server}`, 1, response.status);
    }
    await this.options.store.set(this.server, { ...stored, accessToken: tokens.accessToken, refreshToken: tokens.refreshToken });
    return tokens.accessToken;
  }

  private async send(method: string, url: string, body: unknown, token: string | undefined, timeoutMs: number): Promise<Response> {
    const headers: Record<string, string> = { Accept: "application/json" };
    if (token) headers.Authorization = `Bearer ${token}`;
    // A signed-in call works in the project asked for; signing in and refreshing name none.
    if (token && this.options.project) headers["X-Cruise-Project"] = this.options.project;
    if (token && this.options.org) headers["X-Cruise-Org"] = this.options.org;
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const started = this.now();
    // The sign-in code in the exchange call's query is a credential: never let it reach a terminal or a log.
    if (this.options.verbose) this.log(`-> ${method} ${url.replace(/([?&]code=)[^&]*/, "$1***")}`);
    let response: Response;
    try {
      response = await this.fetchImpl(url, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        redirect: "manual",
        // Covers the body as well: reading it after this fires fails like the request itself (see `text`).
        signal: AbortSignal.timeout(timeoutMs),
      });
    } catch (error) {
      if (timedOut(error)) throw new PortalTimeoutError(this.server, timeoutMs);
      const failure = error as Error & { cause?: { message?: string } };
      throw new CliError(`Cannot reach ${this.server}: ${failure.cause?.message || failure.message}`);
    }
    if (this.options.verbose) this.log(`<- ${response.status} (${this.now() - started} ms)`);
    this.learnClock(response);
    return response;
  }

  /** Every answer, an error page included, says in its `Date` header when the portal (or the proxy in front of it) produced it. */
  private learnClock(response: Response): void {
    const stamped = Date.parse(response.headers.get("date") ?? "");
    if (!Number.isNaN(stamped)) this.clockOffset = stamped - this.now();
  }

  private url(path: string, query?: Query): string {
    const url = new URL(this.server + path);
    for (const [key, value] of Object.entries(query ?? {})) {
      if (value === undefined) continue;
      for (const item of Array.isArray(value) ? value : [value]) url.searchParams.append(key, String(item));
    }
    return url.toString();
  }

  private async parse<T>(response: Response, timeoutMs: number): Promise<T> {
    if (response.status === 204) return undefined as T;
    const text = await this.text(response, timeoutMs);
    if (!text) return undefined as T;
    try {
      return JSON.parse(text) as T;
    } catch {
      throw new CliError(`${response.status} unexpected non-JSON response from ${this.server}`, 1, response.status);
    }
  }

  /**
   * `<status> <context>: <message>`, dropping whichever of the two is missing. The message comes from the portal's
   * `{message}` or `{error}` body, else the reason phrase, else (for a redirect) the target it pointed at.
   */
  private async toError(response: Response, timeoutMs: number, context?: string): Promise<CliError> {
    const text = await this.text(response, timeoutMs);
    let message = response.statusText;
    // The portal answers errors in JSON; a proxy in front of it answers with its own page.
    let fromPortal = false;
    let code: string | undefined;
    try {
      const parsed: unknown = JSON.parse(text);
      if (parsed !== null && typeof parsed === "object") {
        fromPortal = true;
        const body = parsed as { message?: string; error?: string; code?: string };
        message = body.message ?? body.error ?? message;
        if (typeof body.code === "string") code = body.code;
      }
    } catch {
      if (text.trimStart().startsWith("<")) {
        // nginx (and friends) serve their own HTML error page during a deploy; the status text is the useful part.
        message = response.statusText || "the portal answered with an HTML error page";
      } else if (text) {
        message = text.slice(0, 300).replace(/\s+/g, " ").trim();
      }
    }
    message ||= response.status >= 300 && response.status < 400 ? `redirected to ${response.headers.get("location") ?? "?"}` : "";
    const parts = [String(response.status), context && message ? `${context}:` : context, message];
    const hint = code ? REFUSAL_HINTS[code] : undefined;
    const summary = parts.filter(Boolean).join(" ") + (hint ? ` ${hint}` : "");
    if (!fromPortal && (response.status === 502 || response.status === 504)) return new PortalGatewayError(summary, response.status);
    return new CliError(summary, 1, response.status);
  }

  /**
   * The body. The request's timeout still runs while it arrives, and running out there is no answer in time too; a
   * connection that drops meanwhile loses the answer.
   */
  private async text(response: Response, timeoutMs: number): Promise<string> {
    try {
      return await response.text();
    } catch (error) {
      if (timedOut(error)) throw new PortalTimeoutError(this.server, timeoutMs);
      const failure = error as { message?: string; cause?: { message?: string } } | null | undefined;
      throw new PortalAnswerLostError(this.server, failure?.cause?.message || failure?.message || String(error));
    }
  }
}

/**
 * The request's `AbortSignal.timeout` fired. Fetch rejects with its TimeoutError; a body read it cuts off rejects with
 * that or, on some Node versions, an AbortError. No other signal is ever passed, so both mean the time ran out.
 */
function timedOut(error: unknown): boolean {
  const name = (error as { name?: unknown } | null | undefined)?.name;
  return name === "TimeoutError" || name === "AbortError";
}
