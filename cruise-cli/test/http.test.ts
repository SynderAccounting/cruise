import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../src/api/http.js";
import type { ServerCredentials } from "../src/config/credentials.js";
import { AuthRequiredError, CliError, PortalAnswerLostError, PortalGatewayError, PortalTimeoutError, outcomeUnknown } from "../src/errors.js";
import { MemoryStore, fakeJwt, freshToken, jsonResponse, redirectResponse } from "./fixtures.js";

const server = "https://portal.test";
const now = 1_700_000_000_000;

afterEach(() => {
  vi.restoreAllMocks();
});

/** What fetch, or a body read, rejects with when the request's `AbortSignal.timeout` fires. */
const timedOut = () => Object.assign(new Error("The operation was aborted due to timeout"), { name: "TimeoutError" });

/** What a body read rejects with when the connection drops; undici puts the socket's reason in `cause`. */
const terminated = (cause?: string) => Object.assign(new TypeError("terminated"), cause ? { cause: new Error(cause) } : {});

/** A response whose body cannot be read: the request's timeout fired, or the connection dropped, after the headers arrived. */
function bodyFails(response: Response, error: unknown): Response {
  return Object.assign(response, { text: () => Promise.reject(error) });
}

function client(fetchImpl: ReturnType<typeof vi.fn>, store = new MemoryStore(), envToken?: string) {
  return new ApiClient({ server, store, envToken, fetchImpl: fetchImpl as unknown as typeof fetch, now: () => now, log: () => {} });
}

async function loggedIn(accessToken = freshToken(now)) {
  const store = new MemoryStore();
  await store.set(server, { accessToken, refreshToken: "refresh-1", email: "kate@acme.example" });
  return store;
}

function calls(fetchImpl: ReturnType<typeof vi.fn>): Array<{ url: string; init: RequestInit }> {
  return fetchImpl.mock.calls.map(([url, init]) => ({ url: String(url), init: init as RequestInit }));
}

function authorization(call: { init: RequestInit }): string | undefined {
  return (call.init.headers as Record<string, string>).Authorization;
}

const refreshed = () => jsonResponse(200, { accessToken: "new-access", refreshToken: "refresh-2", tokenType: "Bearer" });
const unauthorized = () => jsonResponse(401, { message: "Authentication required", errors: null });

describe("ApiClient project", () => {
  it("names the project on every signed-in call, and none on the refresh", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi.fn().mockResolvedValueOnce(refreshed()).mockResolvedValueOnce(jsonResponse(200, { ok: true }));
    const api = new ApiClient({ server, store, project: "qa-automation", fetchImpl: fetchImpl as unknown as typeof fetch, now: () => now, log: () => {} });

    await api.request("GET", "/api/delivery/page");

    const [refresh, page] = calls(fetchImpl);
    expect((refresh.init.headers as Record<string, string>)["X-Cruise-Project"]).toBeUndefined();
    expect((page.init.headers as Record<string, string>)["X-Cruise-Project"]).toBe("qa-automation");
  });

  it("names no project when none is asked for", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { ok: true }));

    await client(fetchImpl, await loggedIn()).request("GET", "/api/delivery/page");

    expect((calls(fetchImpl)[0].init.headers as Record<string, string>)["X-Cruise-Project"]).toBeUndefined();
  });
});

describe("ApiClient organization", () => {
  it("names the organization on every signed-in call, and none on the refresh", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi.fn().mockResolvedValueOnce(refreshed()).mockResolvedValueOnce(jsonResponse(200, { ok: true }));
    const api = new ApiClient({ server, store, org: "acme", fetchImpl: fetchImpl as unknown as typeof fetch, now: () => now, log: () => {} });

    await api.request("GET", "/api/delivery/page");

    const [refresh, page] = calls(fetchImpl);
    expect((refresh.init.headers as Record<string, string>)["X-Cruise-Org"]).toBeUndefined();
    expect((page.init.headers as Record<string, string>)["X-Cruise-Org"]).toBe("acme");
  });

  it("names no organization when none is asked for", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { ok: true }));

    await client(fetchImpl, await loggedIn()).request("GET", "/api/delivery/page");

    expect((calls(fetchImpl)[0].init.headers as Record<string, string>)["X-Cruise-Org"]).toBeUndefined();
  });

  it.each([
    ["AMBIGUOUS_PROJECT", "403 Project key is in several organizations — name the organization: --org <slug> or --project <org>/<key>; `cruise orgs` lists them"],
    ["NO_ORGANIZATION_ACCESS", "403 Project key is in several organizations — `cruise orgs` lists yours"],
    ["NO_PROJECT_ACCESS", "403 Project key is in several organizations — `cruise orgs` lists your projects"],
  ])("adds the hint for a 403 coded %s", async (code, expected) => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(403, { message: "Project key is in several organizations", code }));

    await expect(client(fetchImpl, await loggedIn()).request("GET", "/api/delivery/page")).rejects.toMatchObject({ message: expected, exitCode: 1 });
  });

  it("adds nothing to a 403 with another code or none", async () => {
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(403, { message: "Forbidden", code: "SOMETHING_ELSE" }))
      .mockResolvedValueOnce(jsonResponse(403, { message: "Forbidden" }));
    const api = client(fetchImpl, await loggedIn());

    await expect(api.request("GET", "/x")).rejects.toMatchObject({ message: "403 Forbidden" });
    await expect(api.request("GET", "/x")).rejects.toMatchObject({ message: "403 Forbidden" });
  });
});

describe("ApiClient.request", () => {
  it("sends the stored bearer token, JSON accept header and repeated query keys", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { ok: true }));
    const store = await loggedIn();

    const body = await client(fetchImpl, store).request<{ ok: boolean }>("GET", "/api/delivery/page", {
      query: { mine: true, phase: ["IMPLEMENT", "REVIEW"], q: undefined, size: 50 },
    });

    expect(body).toEqual({ ok: true });
    const [call] = calls(fetchImpl);
    expect(call.url).toBe("https://portal.test/api/delivery/page?mine=true&phase=IMPLEMENT&phase=REVIEW&size=50");
    const headers = call.init.headers as Record<string, string>;
    expect(headers.Authorization).toBe(`Bearer ${(await store.get(server))!.accessToken}`);
    expect(headers.Accept).toBe("application/json");
    expect(call.init.redirect).toBe("manual");
  });

  it("refreshes ahead of expiry and saves the new pair", async () => {
    const expiring = fakeJwt({ exp: now / 1000 + 10 });
    const store = await loggedIn(expiring);
    const fetchImpl = vi.fn().mockResolvedValueOnce(refreshed()).mockResolvedValueOnce(jsonResponse(200, { email: "kate@acme.example" }));

    await client(fetchImpl, store).request("GET", "/api/auth/me");

    const [refresh, me] = calls(fetchImpl);
    expect(refresh.url).toBe("https://portal.test/api/auth/refresh");
    expect(JSON.parse(refresh.init.body as string)).toEqual({ refreshToken: "refresh-1" });
    expect(authorization(me)).toBe("Bearer new-access");
    expect(await store.get(server)).toEqual({ accessToken: "new-access", refreshToken: "refresh-2", email: "kate@acme.example" });
  });

  it("shares one refresh between parallel requests", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi
      .fn()
      .mockImplementation(async (input: string | URL) =>
        String(input).endsWith("/api/auth/refresh") ? refreshed() : jsonResponse(200, { ok: true }),
      );
    const api = client(fetchImpl, store);

    const results = await Promise.all([api.request("GET", "/api/auth/me"), api.request("GET", "/api/delivery/page")]);

    expect(results).toEqual([{ ok: true }, { ok: true }]);
    const made = calls(fetchImpl);
    expect(made.filter((call) => call.url.endsWith("/api/auth/refresh"))).toHaveLength(1);
    expect(made.filter((call) => !call.url.endsWith("/api/auth/refresh")).map(authorization)).toEqual(["Bearer new-access", "Bearer new-access"]);
    expect(await store.get(server)).toMatchObject({ accessToken: "new-access", refreshToken: "refresh-2" });
  });

  it("a pre-flight refresh followed by a refused request ends the session", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi.fn().mockResolvedValueOnce(refreshed()).mockResolvedValueOnce(unauthorized());

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toBeInstanceOf(AuthRequiredError);

    expect(fetchImpl).toHaveBeenCalledTimes(2);
    expect(await store.get(server)).toBeUndefined();
  });

  it("refreshes once after a 401 and retries", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(refreshed())
      .mockResolvedValueOnce(jsonResponse(200, { email: "kate@acme.example" }));

    const body = await client(fetchImpl, store).request<{ email: string }>("GET", "/api/auth/me");

    expect(body.email).toBe("kate@acme.example");
    expect(calls(fetchImpl).map((c) => c.url)).toEqual([
      "https://portal.test/api/auth/me",
      "https://portal.test/api/auth/refresh",
      "https://portal.test/api/auth/me",
    ]);
  });

  it("retries with the token another caller refreshed instead of declaring the session gone", async () => {
    const old = freshToken(now);
    const store = await loggedIn(old);
    const fetchImpl = vi.fn().mockImplementation(async (_input: string | URL, init: RequestInit) => {
      if ((init.headers as Record<string, string>).Authorization !== `Bearer ${old}`) return jsonResponse(200, { email: "kate@acme.example" });
      // Another caller (or process) refreshed while this request was in flight.
      await store.set(server, { accessToken: "new-access", refreshToken: "refresh-2", email: "kate@acme.example" });
      return unauthorized();
    });

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).resolves.toEqual({ email: "kate@acme.example" });
    expect(calls(fetchImpl).map((call) => [call.url, authorization(call)])).toEqual([
      ["https://portal.test/api/auth/me", `Bearer ${old}`],
      ["https://portal.test/api/auth/me", "Bearer new-access"],
    ]);
  });

  it("treats a redirect like a 401 (a backend without the JSON entry point)", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(redirectResponse("https://portal.test/oauth2/authorization/google"))
      .mockResolvedValueOnce(refreshed())
      .mockResolvedValueOnce(jsonResponse(200, { email: "kate@acme.example" }));

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).resolves.toEqual({ email: "kate@acme.example" });
  });

  it("forgets the server and asks for a login when the refresh is refused", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(400, { message: "Invalid refresh token", errors: null }));

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toBeInstanceOf(AuthRequiredError);
    expect(await store.get(server)).toBeUndefined();
  });

  it("forgets the server when the retry after a refresh is refused too", async () => {
    const store = await loggedIn();
    const fetchImpl = vi.fn().mockResolvedValueOnce(unauthorized()).mockResolvedValueOnce(refreshed()).mockResolvedValueOnce(unauthorized());

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toBeInstanceOf(AuthRequiredError);
    expect(await store.get(server)).toBeUndefined();
    expect(fetchImpl).toHaveBeenCalledTimes(3);
  });

  it("keeps the credentials when the refresh fails for a reason other than the token", async () => {
    const store = await loggedIn();
    const fetchImpl = vi.fn().mockResolvedValueOnce(unauthorized()).mockResolvedValueOnce(jsonResponse(503, { message: "down", errors: null }));

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toMatchObject({
      name: "CliError",
      message: "503 token refresh failed: down",
      exitCode: 1,
      status: 503,
    });
    expect(await store.get(server)).toMatchObject({ refreshToken: "refresh-1" });
    expect(fetchImpl).toHaveBeenCalledTimes(2);
  });

  it("recovers after a transient refresh failure", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(503, { message: "down", errors: null }))
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(refreshed())
      .mockResolvedValueOnce(jsonResponse(200, { email: "kate@acme.example" }));
    const api = client(fetchImpl, store);

    await expect(api.request("GET", "/api/auth/me")).rejects.toMatchObject({ message: "503 token refresh failed: down" });
    await expect(api.request<{ email: string }>("GET", "/api/auth/me")).resolves.toEqual({ email: "kate@acme.example" });

    expect(await store.get(server)).toMatchObject({ accessToken: "new-access", refreshToken: "refresh-2" });
    expect(calls(fetchImpl).filter((call) => call.url.endsWith("/api/auth/refresh"))).toHaveLength(2);
  });

  it("a shared refresh that fails hands every waiter the same error and keeps the credentials", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(503, { message: "down", errors: null }));
    const api = client(fetchImpl, store);

    const [errorA, errorB] = await Promise.all([
      api.request("GET", "/api/auth/me").catch((e: unknown) => e),
      api.request("GET", "/api/delivery/page").catch((e: unknown) => e),
    ]);

    expect(errorA).toBe(errorB);
    expect(errorA).toMatchObject({ name: "CliError", message: "503 token refresh failed: down" });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(await store.get(server)).toMatchObject({ refreshToken: "refresh-1" });
  });

  it("a malformed refresh body is a clear error", async () => {
    const store = await loggedIn();
    const fetchImpl = vi.fn().mockResolvedValueOnce(unauthorized()).mockResolvedValueOnce(jsonResponse(200, {}));

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toMatchObject({
      name: "CliError",
      message: "200 token refresh failed: malformed response from https://portal.test",
      exitCode: 1,
      status: 200,
    });
    expect(await store.get(server)).toEqual({ accessToken: freshToken(now), refreshToken: "refresh-1", email: "kate@acme.example" });
    expect(fetchImpl).toHaveBeenCalledTimes(2);
  });

  it("asks for a login when there are no credentials at all", async () => {
    const fetchImpl = vi.fn();

    await expect(client(fetchImpl).request("GET", "/api/auth/me")).rejects.toThrow("Not logged in to https://portal.test. Run `cruise login`.");
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it("uses CRUISE_TOKEN as is and never refreshes it", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(unauthorized());

    const error = await client(fetchImpl, new MemoryStore(), "env-token").request("GET", "/api/auth/me").catch((e) => e);

    expect(error).toBeInstanceOf(CliError);
    expect((error as CliError).exitCode).toBe(2);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(authorization(calls(fetchImpl)[0])).toBe("Bearer env-token");
  });

  it("maps {message} and {error} bodies to the error text and keeps the status", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(404, { message: "Task not found: ACME-1", errors: null }))
      .mockResolvedValueOnce(jsonResponse(409, { error: "Repository init already running" }));
    const api = client(fetchImpl, store);

    const notFound = await api.request<never>("GET", "/api/delivery/by-key/ACME-1").catch((e) => e as CliError);
    const conflict = await api.request<never>("POST", "/api/delivery/repos/init").catch((e) => e as CliError);

    expect(notFound.message).toBe("404 Task not found: ACME-1");
    expect(notFound.status).toBe(404);
    expect(conflict.message).toBe("409 Repository init already running");
  });

  it("uses the response's status text for an HTML error page", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValue(new Response("<html><body><h1>502 Bad Gateway</h1></body></html>", { status: 502, statusText: "Bad Gateway" }));

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toMatchObject({
      name: "PortalGatewayError",
      message: "502 Bad Gateway",
      status: 502,
    });
  });

  it("names an HTML error page explicitly when there is no status text", async () => {
    const store = await loggedIn();
    const fetchImpl = vi.fn().mockResolvedValue(new Response("<html><body>nginx</body></html>", { status: 502, statusText: "" }));

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toMatchObject({
      name: "PortalGatewayError",
      message: "502 the portal answered with an HTML error page",
      status: 502,
    });
  });

  it("an error page of the proxy in front of the portal (502, 504) leaves the outcome unknown", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(new Response("<html><body><h1>504 Gateway Time-out</h1></body></html>", { status: 504, statusText: "Gateway Time-out" }))
      .mockResolvedValueOnce(new Response("", { status: 502, statusText: "Bad Gateway" }));
    const api = client(fetchImpl, store);

    const page = await api.request("POST", "/api/delivery/task-1/start-phase").catch((e: unknown) => e);
    const empty = await api.request("POST", "/api/delivery/task-1/start-phase").catch((e: unknown) => e);

    expect(page).toBeInstanceOf(PortalGatewayError);
    expect(page).toMatchObject({ message: "504 Gateway Time-out", status: 504, exitCode: 1 });
    expect(outcomeUnknown(page)).toBe(true);
    expect(empty).toBeInstanceOf(PortalGatewayError);
    expect(outcomeUnknown(empty)).toBe(true);
  });

  it("the portal's own 502, its JSON answer about Jira or GitHub, is a verdict and not an unknown outcome", async () => {
    const store = await loggedIn();
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(502, { message: "Jira: Issue does not exist or you do not have permission to see it." }));

    const error = await client(fetchImpl, store).request("POST", "/api/delivery/create").catch((e: unknown) => e);

    expect(error).not.toBeInstanceOf(PortalGatewayError);
    expect(error).toMatchObject({ message: "502 Jira: Issue does not exist or you do not have permission to see it.", status: 502 });
    expect(outcomeUnknown(error)).toBe(false);
  });

  it("a token refresh that meets the proxy's page leaves the call it was for unsent, so that call's outcome is known", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi.fn().mockResolvedValue(new Response("<html>502</html>", { status: 502, statusText: "Bad Gateway" }));

    const error = await client(fetchImpl, store).request("POST", "/api/delivery/task-1/start-phase", { timeoutMs: 150_000 }).catch((e: unknown) => e);

    expect(error).toMatchObject({ message: "502 token refresh failed: Bad Gateway", status: 502 });
    expect(outcomeUnknown(error)).toBe(false);
    expect(calls(fetchImpl).map((call) => call.url)).toEqual(["https://portal.test/api/auth/refresh"]);
  });

  it("collapses a plain-text error body onto one line", async () => {
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValue(new Response("Internal error:\n\n  at foo.bar\n  at baz.qux\n", { status: 500, statusText: "Internal Server Error" }));

    const error = await client(fetchImpl, store).request<never>("GET", "/api/auth/me").catch((e) => e as CliError);

    expect(error.message).toBe("500 Internal error: at foo.bar at baz.qux");
    expect(error.message).not.toContain("\n");
  });

  it("a non-JSON 2xx body is a clear error", async () => {
    const store = await loggedIn();
    const fetchImpl = vi.fn().mockResolvedValue(new Response("<html>", { status: 200 }));

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toMatchObject({
      name: "CliError",
      message: "200 unexpected non-JSON response from https://portal.test",
      exitCode: 1,
      status: 200,
    });
  });

  it("sends no token with auth=false and does not refresh on a 3xx there", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(redirectResponse("https://elsewhere"));

    const error = await client(fetchImpl)
      .request<never>("POST", "/api/auth/oauth2/exchange", { query: { code: "abc" }, auth: false })
      .catch((e) => e as CliError);

    expect(error.message).toBe("302 redirected to https://elsewhere");
    expect(error.status).toBe(302);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(authorization(calls(fetchImpl)[0])).toBeUndefined();
  });

  it("uses an explicit token when given, without touching the store", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { email: "kate@acme.example" }));

    await client(fetchImpl).request("GET", "/api/auth/me", { token: "explicit" });

    expect(authorization(calls(fetchImpl)[0])).toBe("Bearer explicit");
  });

  it("wraps network failures", async () => {
    const fetchImpl = vi.fn().mockRejectedValue(new TypeError("fetch failed"));
    const store = await loggedIn();

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toThrow("Cannot reach https://portal.test: fetch failed");
  });

  it("shows the cause of a network failure", async () => {
    const failure = Object.assign(new TypeError("fetch failed"), { cause: new Error("connect ECONNREFUSED 127.0.0.1:8080") });
    const fetchImpl = vi.fn().mockRejectedValue(failure);
    const store = await loggedIn();

    await expect(client(fetchImpl, store).request("GET", "/api/auth/me")).rejects.toThrow(
      "Cannot reach https://portal.test: connect ECONNREFUSED 127.0.0.1:8080",
    );
  });

  it("a timeout reads as no response within 30 s", async () => {
    const fetchImpl = vi.fn().mockRejectedValue(timedOut());
    const store = await loggedIn();

    const error = await client(fetchImpl, store).request("GET", "/api/auth/me").catch((e: unknown) => e);

    expect(error).toBeInstanceOf(PortalTimeoutError);
    expect(error).toMatchObject({ message: "Cannot reach https://portal.test: no response within 30 s", exitCode: 1 });
  });

  it("waits 30 s unless the request asks for longer, and names the time it waited", async () => {
    const timeout = vi.spyOn(AbortSignal, "timeout");
    const fetchImpl = vi.fn().mockResolvedValueOnce(jsonResponse(200, { ok: true })).mockRejectedValueOnce(timedOut());
    const api = client(fetchImpl, await loggedIn());

    await api.request("GET", "/api/delivery/page");
    const error = await api.request("POST", "/api/delivery/task-1/start-phase", { timeoutMs: 150_000 }).catch((e: unknown) => e);

    expect(timeout.mock.calls).toEqual([[30_000], [150_000]]);
    expect(error).toBeInstanceOf(PortalTimeoutError);
    expect((error as Error).message).toBe("Cannot reach https://portal.test: no response within 150 s");
  });

  it("a timeout while reading the answer reads as no response in time, not as a crash", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(bodyFails(jsonResponse(200, { ok: true }), timedOut()));
    const store = await loggedIn();

    const error = await client(fetchImpl, store).request("GET", "/api/auth/me").catch((e: unknown) => e);

    expect(error).toBeInstanceOf(PortalTimeoutError);
    expect((error as Error).message).toBe("Cannot reach https://portal.test: no response within 30 s");
  });

  it("so does an error page cut off while reading it, also when the read reports an AbortError", async () => {
    const aborted = new DOMException("This operation was aborted", "AbortError");
    const fetchImpl = vi.fn().mockResolvedValue(bodyFails(jsonResponse(504, { message: "Gateway Timeout" }), aborted));
    const store = await loggedIn();

    const error = await client(fetchImpl, store).request("POST", "/api/delivery/task-1/advance", { timeoutMs: 150_000 }).catch((e: unknown) => e);

    expect(error).toBeInstanceOf(PortalTimeoutError);
    expect((error as Error).message).toBe("Cannot reach https://portal.test: no response within 150 s");
  });

  it("a token refresh cut off while reading its answer is no response in time, not a malformed answer, and the call waits unsent", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi.fn().mockResolvedValue(bodyFails(refreshed(), timedOut()));

    const error = await client(fetchImpl, store).request("POST", "/api/delivery/task-1/start-phase", { timeoutMs: 150_000 }).catch((e: unknown) => e);

    expect(error).toBeInstanceOf(CliError);
    expect(outcomeUnknown(error)).toBe(false);
    // The refresh is a call of its own, with the usual 30 s.
    expect((error as Error).message).toBe("Cannot reach https://portal.test: no response within 30 s");
    expect(await store.get(server)).toMatchObject({ refreshToken: "refresh-1" });
  });

  it("a connection dropped while reading the answer is a lost answer whose outcome is unknown, not a crash", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(bodyFails(jsonResponse(200, { ok: true }), terminated()));
    const store = await loggedIn();

    const error = await client(fetchImpl, store).request("POST", "/api/delivery/task-1/start-phase", { timeoutMs: 150_000 }).catch((e: unknown) => e);

    expect(error).toBeInstanceOf(PortalAnswerLostError);
    expect(error).toMatchObject({ message: "Lost the connection to https://portal.test while reading its answer: terminated", exitCode: 1 });
    expect(outcomeUnknown(error)).toBe(true);
  });

  it("names the socket's reason for a dropped connection when there is one, also for an error page", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(bodyFails(jsonResponse(504, { message: "Gateway Timeout" }), terminated("other side closed")));
    const store = await loggedIn();

    const error = await client(fetchImpl, store).request("GET", "/api/auth/me").catch((e: unknown) => e);

    expect(error).toBeInstanceOf(PortalAnswerLostError);
    expect((error as Error).message).toBe("Lost the connection to https://portal.test while reading its answer: other side closed");
  });

  it("a token refresh whose connection drops while reading its answer is a lost answer, not a malformed one, and the call waits unsent", async () => {
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi.fn().mockResolvedValue(bodyFails(refreshed(), terminated()));

    const error = await client(fetchImpl, store).request("POST", "/api/delivery/task-1/start-phase").catch((e: unknown) => e);

    expect((error as Error).message).toBe("Lost the connection to https://portal.test while reading its answer: terminated");
    expect(outcomeUnknown(error)).toBe(false);
    expect(await store.get(server)).toMatchObject({ refreshToken: "refresh-1" });
  });

  it("verbose never logs the OAuth code", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(refreshed());
    const lines: string[] = [];
    const api = new ApiClient({
      server,
      store: new MemoryStore(),
      fetchImpl: fetchImpl as unknown as typeof fetch,
      now: () => now,
      verbose: true,
      log: (line) => lines.push(line),
    });

    await api.request("POST", "/api/auth/oauth2/exchange", { query: { code: "secret" }, auth: false });

    expect(lines).toEqual(["-> POST https://portal.test/api/auth/oauth2/exchange?code=***", "<- 200 (0 ms)"]);
    expect(lines.some((line) => line.includes("secret"))).toBe(false);
  });

  it("renews the token again when a long-running command outlives the refreshed one", async () => {
    let clock = now;
    const first = fakeJwt({ exp: now / 1000 + 3600 });
    const second = fakeJwt({ exp: now / 1000 + 7200 });
    const store = await loggedIn(fakeJwt({ exp: now / 1000 + 10 }));
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: first, refreshToken: "refresh-2", tokenType: "Bearer" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: 1 }))
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: second, refreshToken: "refresh-3", tokenType: "Bearer" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: 2 }));
    const api = new ApiClient({ server, store, fetchImpl: fetchImpl as unknown as typeof fetch, now: () => clock, log: () => {} });

    await api.request("GET", "/api/delivery/page");
    clock = now + 3_590_000;
    await api.request("GET", "/api/delivery/page");

    expect(calls(fetchImpl).map((c) => c.url.replace(server, ""))).toEqual([
      "/api/auth/refresh",
      "/api/delivery/page",
      "/api/auth/refresh",
      "/api/delivery/page",
    ]);
    expect(JSON.parse(calls(fetchImpl)[2].init.body as string)).toEqual({ refreshToken: "refresh-2" });
    expect(authorization(calls(fetchImpl)[3])).toBe(`Bearer ${second}`);
    expect((await store.get(server))?.refreshToken).toBe("refresh-3");
  });

  it("renews a refused token that was refreshed more than a minute ago", async () => {
    let clock = now;
    const first = fakeJwt({ exp: now / 1000 + 3600 });
    const second = fakeJwt({ exp: now / 1000 + 7200 });
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: first, refreshToken: "refresh-2", tokenType: "Bearer" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: 1 }))
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: second, refreshToken: "refresh-3", tokenType: "Bearer" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: 2 }));
    const api = new ApiClient({ server, store, fetchImpl: fetchImpl as unknown as typeof fetch, now: () => clock, log: () => {} });

    await api.request("GET", "/api/auth/me");
    clock = now + 61_000;

    await expect(api.request("GET", "/api/auth/me")).resolves.toEqual({ ok: 2 });
    expect(authorization(calls(fetchImpl)[5])).toBe(`Bearer ${second}`);
    expect((await store.get(server))?.accessToken).toBe(second);
  });

  it("a token refused within a minute of its refresh still ends the session", async () => {
    let clock = now;
    const first = fakeJwt({ exp: now / 1000 + 3600 });
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: first, refreshToken: "refresh-2", tokenType: "Bearer" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: 1 }))
      .mockResolvedValueOnce(unauthorized());
    const api = new ApiClient({ server, store, fetchImpl: fetchImpl as unknown as typeof fetch, now: () => clock, log: () => {} });

    await api.request("GET", "/api/auth/me");
    clock = now + 30_000;

    await expect(api.request("GET", "/api/auth/me")).rejects.toBeInstanceOf(AuthRequiredError);
    expect(await store.get(server)).toBeUndefined();
    expect(fetchImpl).toHaveBeenCalledTimes(4);
  });

  it("skips the pre-flight refresh for a minute after a refresh, so a clock ahead of the server cannot loop", async () => {
    let clock = now;
    const looksExpired = (n: number) => fakeJwt({ exp: now / 1000 - 3600, n });
    const store = await loggedIn(looksExpired(0));
    const fetchImpl = vi.fn().mockImplementation(async (input: string | URL) =>
      String(input).endsWith("/api/auth/refresh")
        ? jsonResponse(200, { accessToken: looksExpired(1), refreshToken: "refresh-2", tokenType: "Bearer" })
        : jsonResponse(200, { ok: true }),
    );
    const api = new ApiClient({ server, store, fetchImpl: fetchImpl as unknown as typeof fetch, now: () => clock, log: () => {} });

    await api.request("GET", "/api/delivery/page");
    clock = now + 30_000;
    await api.request("GET", "/api/delivery/page");
    clock = now + 61_000;
    await api.request("GET", "/api/delivery/page");

    expect(calls(fetchImpl).map((c) => c.url.replace(server, ""))).toEqual([
      "/api/auth/refresh",
      "/api/delivery/page",
      "/api/delivery/page",
      "/api/auth/refresh",
      "/api/delivery/page",
    ]);
    expect(await store.get(server)).toBeDefined();
  });

  it("a refusal that raced a completed refresh retries with the new token instead of ending the session", async () => {
    const store = await loggedIn();
    // Reads that started before the refresh was saved still return the old credentials; request B makes two of them.
    const read = store.get.bind(store);
    const write = store.set.bind(store);
    let staleReads = 0;
    let before: ServerCredentials | undefined;
    store.set = async (s: string, credentials: ServerCredentials) => {
      before = await read(s);
      staleReads = 2;
      await write(s, credentials);
    };
    store.get = async (s: string) => {
      if (staleReads > 0) {
        staleReads -= 1;
        return before;
      }
      return read(s);
    };
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(refreshed())
      .mockResolvedValueOnce(jsonResponse(200, { ok: "a" }))
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(200, { ok: "b" }));
    const api = client(fetchImpl, store);

    await expect(api.request("GET", "/api/auth/me")).resolves.toEqual({ ok: "a" });
    await expect(api.request("GET", "/api/auth/me")).resolves.toEqual({ ok: "b" });

    expect(calls(fetchImpl).filter((c) => c.url.endsWith("/api/auth/refresh"))).toHaveLength(1);
    expect(authorization(calls(fetchImpl)[4])).toBe("Bearer new-access");
    expect((await read(server))?.accessToken).toBe("new-access");
  });

  it("a clock set back after a refresh does not end the session on the next refusal", async () => {
    let clock = now;
    const first = fakeJwt({ exp: now / 1000 + 3600 });
    const second = fakeJwt({ exp: now / 1000 + 7200 });
    const store = await loggedIn();
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: first, refreshToken: "refresh-2", tokenType: "Bearer" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: 1 }))
      .mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: second, refreshToken: "refresh-3", tokenType: "Bearer" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: 2 }));
    const api = new ApiClient({ server, store, fetchImpl: fetchImpl as unknown as typeof fetch, now: () => clock, log: () => {} });

    await api.request("GET", "/api/auth/me");
    clock = now - 3_600_000;

    await expect(api.request("GET", "/api/auth/me")).resolves.toEqual({ ok: 2 });
  });
});

describe("ApiClient.portalNow", () => {
  /** An answer stamped by a portal whose clock reads `at`. */
  const stamped = (at: number, body: unknown = { ok: true }) => jsonResponse(200, body, { date: new Date(at).toUTCString() });

  it("is the local clock until an answer tells the portal's time", () => {
    expect(client(vi.fn()).portalNow()).toBe(now);
  });

  it("follows the Date header of the last answer, to the second", async () => {
    const fetchImpl = vi.fn().mockResolvedValueOnce(stamped(now + 600_000)).mockResolvedValueOnce(stamped(now - 90_000));
    const api = client(fetchImpl, await loggedIn());

    await api.request("GET", "/api/auth/me");
    expect(api.portalNow()).toBe(now + 600_000);
    await api.request("GET", "/api/auth/me");
    expect(api.portalNow()).toBe(now - 90_000);
  });

  it("keeps what it learnt when an answer has no readable Date", async () => {
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(stamped(now + 600_000))
      .mockResolvedValueOnce(jsonResponse(200, { ok: true }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: true }, { date: "yesterday" }));
    const api = client(fetchImpl, await loggedIn());

    await api.request("GET", "/api/auth/me");
    await api.request("GET", "/api/auth/me");
    await api.request("GET", "/api/auth/me");

    expect(api.portalNow()).toBe(now + 600_000);
  });

  it("learns from an error answer too", async () => {
    const fetchImpl = vi.fn().mockResolvedValueOnce(jsonResponse(409, { message: "busy" }, { date: new Date(now + 60_000).toUTCString() }));
    const api = client(fetchImpl, await loggedIn());

    await expect(api.request("POST", "/api/delivery/x/advance")).rejects.toThrow("409 busy");
    expect(api.portalNow()).toBe(now + 60_000);
  });

  it("judges a token's expiry by the portal's clock once it knows it, so a clock hours ahead stops refreshing every minute", async () => {
    const behind = 2 * 3_600_000;
    let clock = now;
    // Tokens the portal issues for an hour by its own clock, which reads two hours earlier than the local one.
    const issued = (n: number) => fakeJwt({ exp: (now - behind + 3_600_000) / 1000, n });
    const store = await loggedIn(issued(0));
    const fetchImpl = vi.fn().mockImplementation(async (input: string | URL) =>
      String(input).endsWith("/api/auth/refresh")
        ? stamped(clock - behind, { accessToken: issued(1), refreshToken: "refresh-2", tokenType: "Bearer" })
        : stamped(clock - behind),
    );
    const api = new ApiClient({ server, store, fetchImpl: fetchImpl as unknown as typeof fetch, now: () => clock, log: () => {} });

    await api.request("GET", "/api/delivery/page");
    clock = now + 61_000;
    await api.request("GET", "/api/delivery/page");

    expect(calls(fetchImpl).map((c) => c.url.replace(server, ""))).toEqual(["/api/auth/refresh", "/api/delivery/page", "/api/delivery/page"]);
  });
});
