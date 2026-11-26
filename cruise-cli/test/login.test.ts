import { describe, expect, it, vi } from "vitest";
import { newState, runLogin, startLoopback } from "../src/auth/login.js";
import { CliError } from "../src/errors.js";
import { MemoryStore, jsonResponse } from "./fixtures.js";

const server = "https://portal.test";

describe("newState", () => {
  it("is base64url and long enough for the UI's validation", () => {
    const state = newState();
    expect(state).toMatch(/^[A-Za-z0-9_-]{16,128}$/);
    expect(newState()).not.toBe(state);
  });
});

describe("startLoopback", () => {
  it("rejects a wrong state with 400 and keeps waiting for the right one", async () => {
    const state = newState();
    const loopback = await startLoopback(state, 5_000, async (code) => ({ email: `${code}@acme.example`, roles: ["USER"] }));

    const wrong = await fetch(`http://127.0.0.1:${loopback.port}/callback?code=abc&state=other`);
    expect(wrong.status).toBe(400);

    const right = await fetch(`http://127.0.0.1:${loopback.port}/callback?code=abc&state=${state}`);
    expect(right.status).toBe(200);
    expect(right.headers.get("referrer-policy")).toBe("no-referrer");
    expect(await right.text()).toContain("Signed in as abc@acme.example");
    await expect(loopback.done).resolves.toEqual({ email: "abc@acme.example", roles: ["USER"] });
  });

  it("answers 404 off the callback path", async () => {
    const loopback = await startLoopback(newState(), 5_000, async () => ({ email: "x", roles: [] }));
    const response = await fetch(`http://127.0.0.1:${loopback.port}/other`);
    expect(response.status).toBe(404);
    loopback.close();
  });

  it("fails on an error callback and escapes what the URL said", async () => {
    const state = newState();
    const loopback = await startLoopback(state, 5_000, async () => ({ email: "x", roles: [] }));

    const response = await fetch(`http://127.0.0.1:${loopback.port}/callback?error=${encodeURIComponent("<b>disabled</b>")}&state=${state}`);
    const html = await response.text();
    expect(html).toContain("Sign-in failed: &lt;b&gt;disabled&lt;/b&gt;");
    expect(html).not.toContain("<b>disabled</b>");
    await expect(loopback.done).rejects.toThrow("Sign-in failed: <b>disabled</b>");
  });

  it("maps a known error code to a readable reason", async () => {
    const state = newState();
    const loopback = await startLoopback(state, 5_000, async () => ({ email: "x", roles: [] }));

    const response = await fetch(`http://127.0.0.1:${loopback.port}/callback?error=domain_not_allowed&state=${state}`);
    expect(await response.text()).toContain("Sign-in failed: this account's email domain is not allowed on this portal");
    await expect(loopback.done).rejects.toThrow("Sign-in failed: this account's email domain is not allowed on this portal");
  });

  it("shows the reason the portal's sign-in screen sends, escaped", async () => {
    const state = newState();
    const loopback = await startLoopback(state, 5_000, async () => ({ email: "x", roles: [] }));
    const message = encodeURIComponent("Only @partner.io accounts are allowed <b>here</b>");

    const response = await fetch(`http://127.0.0.1:${loopback.port}/callback?error=domain_not_allowed&message=${message}&state=${state}`);
    const page = await response.text();
    expect(page).toContain("Sign-in failed: Only @partner.io accounts are allowed &lt;b&gt;here&lt;/b&gt;");
    await expect(loopback.done).rejects.toThrow("Sign-in failed: Only @partner.io accounts are allowed <b>here</b>");
  });

  it("fails when the exchange fails and shows the reason in the browser", async () => {
    const state = newState();
    const loopback = await startLoopback(state, 5_000, async () => {
      throw new CliError("401");
    });

    const response = await fetch(`http://127.0.0.1:${loopback.port}/callback?code=used&state=${state}`);
    expect(await response.text()).toContain("Sign-in failed: 401");
    await expect(loopback.done).rejects.toBeInstanceOf(CliError);
  });

  it("times out", async () => {
    const loopback = await startLoopback(newState(), 50, async () => ({ email: "x", roles: [] }));
    await expect(loopback.done).rejects.toThrow("Timed out waiting for the browser sign-in.");
  });

  it("answers 400 to an unparsable request target and keeps listening", async () => {
    const loopback = await startLoopback(newState(), 5_000, async () => ({ email: "x", roles: [] }));

    const bad = await fetch(`http://127.0.0.1:${loopback.port}//%zz/`);
    expect(bad.status).toBe(400);

    const other = await fetch(`http://127.0.0.1:${loopback.port}/other`);
    expect(other.status).toBe(404);

    loopback.close();
  });

  it("a slow exchange is not cut off by the timeout once the browser is back", async () => {
    const state = newState();
    const loopback = await startLoopback(state, 100, async () => {
      await new Promise((resolve) => setTimeout(resolve, 300));
      return { email: "slow@acme.example", roles: [] };
    });

    const response = await fetch(`http://127.0.0.1:${loopback.port}/callback?code=abc&state=${state}`);
    expect(await response.text()).toContain("Signed in as slow@acme.example");
    await expect(loopback.done).resolves.toEqual({ email: "slow@acme.example", roles: [] });
  });
});

describe("runLogin", () => {
  it("opens the browser at /cli/login, exchanges the code and stores the tokens", async () => {
    const store = new MemoryStore();
    const fetchImpl = vi.fn(async (input: string | URL | Request) => {
      const url = String(input);
      if (url === `${server}/api/auth/oauth2/exchange?code=abc`) {
        return jsonResponse(200, { accessToken: "access-1", refreshToken: "refresh-1", tokenType: "Bearer" });
      }
      if (url === `${server}/api/auth/me`) {
        return jsonResponse(200, { id: "1", email: "kate@acme.example", firstName: null, lastName: null, roles: ["USER", "DEVELOPER"], authProvider: "GOOGLE" });
      }
      return jsonResponse(404, { message: `unexpected ${url}`, errors: null });
    });
    let opened = "";
    const out: string[] = [];

    const result = runLogin(
      { server, store, noBrowser: false, timeoutMs: 5_000 },
      {
        openBrowser: async (url) => {
          opened = url;
          return true;
        },
        fetchImpl: fetchImpl as unknown as typeof fetch,
        out: (line) => out.push(line),
      },
    );

    await vi.waitFor(() => expect(opened).not.toBe(""));
    const url = new URL(opened);
    expect(`${url.origin}${url.pathname}`).toBe(`${server}/cli/login`);
    const port = url.searchParams.get("port");
    const state = url.searchParams.get("state");
    expect(out[1]).toBe(`If it does not open, visit: ${opened}`);

    const browser = await fetch(`http://127.0.0.1:${port}/callback?code=abc&state=${state}`);
    expect(await browser.text()).toContain("Signed in as kate@acme.example");

    await expect(result).resolves.toEqual({ email: "kate@acme.example", roles: ["USER", "DEVELOPER"] });
    expect(await store.get(server)).toEqual({ accessToken: "access-1", refreshToken: "refresh-1", email: "kate@acme.example" });
  });

  it("warns when CRUISE_TOKEN is set", async () => {
    const out: string[] = [];
    const login = runLogin(
      { server, store: new MemoryStore(), noBrowser: true, timeoutMs: 50, envToken: "env" },
      { openBrowser: async () => true, out: (line) => out.push(line) },
    );
    await expect(login).rejects.toThrow("Timed out");
    expect(out[0]).toContain("CRUISE_TOKEN is set");
  });

  it("--no-browser prints the URL to open", async () => {
    const out: string[] = [];
    const login = runLogin(
      { server, store: new MemoryStore(), noBrowser: true, timeoutMs: 50 },
      { openBrowser: async () => true, out: (line) => out.push(line) },
    );
    await expect(login).rejects.toThrow("Timed out");
    expect(out[0]).toMatch(/^Open this URL to sign in to https:\/\/portal\.test: https:\/\/portal\.test\/cli\/login\?port=/);
  });

  it("a used or expired code gets a friendly message", async () => {
    const store = new MemoryStore();
    const fetchImpl = vi.fn(async (input: string | URL | Request) => {
      const url = String(input);
      if (url === `${server}/api/auth/oauth2/exchange?code=abc`) {
        return new Response(null, { status: 401 });
      }
      return jsonResponse(404, { message: `unexpected ${url}`, errors: null });
    });
    let opened = "";
    const out: string[] = [];

    const result = runLogin(
      { server, store, noBrowser: false, timeoutMs: 5_000 },
      {
        openBrowser: async (url) => {
          opened = url;
          return true;
        },
        fetchImpl: fetchImpl as unknown as typeof fetch,
        out: (line) => out.push(line),
      },
    );
    // Attached immediately so the rejection (triggered by the callback fetch below, across a real
    // network round trip) is never briefly unhandled.
    const rejection = expect(result).rejects.toThrow("The sign-in code was already used or has expired");

    await vi.waitFor(() => expect(opened).not.toBe(""));
    const url = new URL(opened);
    const port = url.searchParams.get("port");
    const state = url.searchParams.get("state");

    const browser = await fetch(`http://127.0.0.1:${port}/callback?code=abc&state=${state}`);
    expect(await browser.text()).toContain("The sign-in code was already used or has expired");

    await rejection;
  });

  it("a rate-limited exchange gets a friendly message", async () => {
    const store = new MemoryStore();
    const fetchImpl = vi.fn(async (input: string | URL | Request) => {
      const url = String(input);
      if (url === `${server}/api/auth/oauth2/exchange?code=abc`) {
        return new Response(null, { status: 429 });
      }
      return jsonResponse(404, { message: `unexpected ${url}`, errors: null });
    });
    let opened = "";

    const result = runLogin(
      { server, store, noBrowser: false, timeoutMs: 5_000 },
      {
        openBrowser: async (url) => {
          opened = url;
          return true;
        },
        fetchImpl: fetchImpl as unknown as typeof fetch,
        out: () => {},
      },
    );
    // Attached immediately so the rejection (triggered by the callback fetch below, across a real
    // network round trip) is never briefly unhandled.
    const rejection = expect(result).rejects.toThrow("The portal is rate-limiting sign-ins");

    await vi.waitFor(() => expect(opened).not.toBe(""));
    const url = new URL(opened);
    const port = url.searchParams.get("port");
    const state = url.searchParams.get("state");

    const browser = await fetch(`http://127.0.0.1:${port}/callback?code=abc&state=${state}`);
    expect(await browser.text()).toContain("The portal is rate-limiting sign-ins");

    await rejection;
  });
});
