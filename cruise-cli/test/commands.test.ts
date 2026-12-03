import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { PassThrough, Readable } from "node:stream";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DeliveryTaskResponse, RepoTargetInfo } from "../src/api/types.js";
import { buildProgram } from "../src/cli.js";
import { terminal } from "../src/commands/confirm.js";
import { jsonResponse, task } from "./fixtures.js";

const server = "https://portal.test";
const id = task().id;

let routes: Map<string, () => Response>;
let requests: Array<{ method: string; path: string; body: unknown; headers: Record<string, string> }>;
let output: string[];
let errors: string[];
let dir: string;

/** Answers a request with the given responses in order, then keeps repeating the last one. */
function answer(method: string, path: string, ...responses: Array<() => Response>) {
  let i = 0;
  routes.set(`${method} ${path}`, () => responses[Math.min(i++, responses.length - 1)]());
}

const at = (overrides: Partial<DeliveryTaskResponse>) => () => jsonResponse(200, task(overrides));
/** A `lastActivityAt` this long before the real clock, which the commands read. */
const ago = (ms: number) => new Date(Date.now() - ms).toISOString();
/** nginx giving up on the portal after 60 s, with its own HTML page. */
const gatewayTimeout = () =>
  new Response(
    "<html><head><title>504 Gateway Time-out</title></head><body><center><h1>504 Gateway Time-out</h1></center><hr><center>nginx</center></body></html>",
    { status: 504, statusText: "Gateway Time-out", headers: { "content-type": "text/html" } },
  );
/** nginx losing the portal (a restart, a crash) with its own HTML page. */
const badGateway = () =>
  new Response("<html><head><title>502 Bad Gateway</title></head><body><center><h1>502 Bad Gateway</h1></center><hr><center>nginx</center></body></html>", {
    status: 502,
    statusText: "Bad Gateway",
    headers: { "content-type": "text/html" },
  });
/** The portal's own 502: Jira or GitHub refused, and the JSON body says why. */
const jiraRefused = () => jsonResponse(502, { message: "Jira: Issue does not exist or you do not have permission to see it." });
/** The connection failing before any answer. */
const unreachable = (): Response => {
  throw new TypeError("fetch failed");
};
/** The portal refusing CRUISE_TOKEN, which the commands run under here. */
const unauthorized = () => jsonResponse(401, { message: "Authentication required", errors: null });
const startingMessage =
  "The portal did not confirm the start; IMPLEMENT of ACME-2291 may still be starting. Check with `cruise status ACME-2291` in a minute before running it again.";
const importMessage =
  "The portal did not confirm the import of ACME-2291; it may still be in progress. Check with `cruise status ACME-2291` before running it again.";
const approvalMessage =
  "The portal did not confirm the approval of PLAN of ACME-2291; it may still be in progress. Check with `cruise status ACME-2291` before approving again.";
/** A start answers at once and is RUNNING with this set until its session launches. */
const preparingSince = "2026-10-04T10:00:00Z";

async function cruise(...args: string[]): Promise<void> {
  await buildProgram().exitOverride().parseAsync(["node", "cruise", ...args]);
}

beforeEach(async () => {
  routes = new Map();
  requests = [];
  output = [];
  errors = [];
  dir = await mkdtemp(join(tmpdir(), "cruise-cli-commands-"));
  vi.stubEnv("CRUISE_URL", server);
  vi.stubEnv("CRUISE_TOKEN", "token");
  vi.stubEnv("CRUISE_CONFIG_DIR", dir);
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: string | URL | Request, init: RequestInit = {}) => {
      const url = new URL(String(input));
      const method = init.method ?? "GET";
      const path = url.pathname + url.search;
      requests.push({
        method,
        path,
        body: init.body ? JSON.parse(init.body as string) : undefined,
        headers: (init.headers ?? {}) as Record<string, string>,
      });
      const handler = routes.get(`${method} ${path}`);
      return handler ? handler() : jsonResponse(500, { message: `unexpected ${method} ${path}`, errors: null });
    }),
  );
  vi.spyOn(process.stdout, "write").mockImplementation(((chunk: string) => {
    output.push(String(chunk).replace(/\n$/, ""));
    return true;
  }) as typeof process.stdout.write);
  vi.spyOn(process.stderr, "write").mockImplementation(((chunk: string) => {
    errors.push(String(chunk).replace(/\n$/, ""));
    return true;
  }) as typeof process.stderr.write);
});

afterEach(async () => {
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  process.exitCode = undefined;
  await rm(dir, { recursive: true, force: true });
});

describe("cruise run", () => {
  it("imports a missing task, gives it repositories and starts it", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", () => jsonResponse(404, { message: "Delivery task not found: ACME-2291", errors: null }));
    answer("POST", "/api/delivery/create", () => jsonResponse(201, task({ phase: "RESEARCH", phaseStatus: "PENDING", repoTargets: [] })));
    answer("PUT", `/api/delivery/${id}/repos`, at({}));
    answer("GET", `/api/delivery/${id}`, at({ phase: "RESEARCH", phaseStatus: "PENDING" }), at({ phase: "RESEARCH", phaseStatus: "RUNNING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, at({ phase: "RESEARCH", phaseStatus: "PENDING" }));

    await cruise("run", "acme-2291", "--repo", "core", "--repo", "web", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      "POST /api/delivery/create",
      `PUT /api/delivery/${id}/repos`,
      `GET /api/delivery/${id}`,
      `POST /api/delivery/${id}/start-phase`,
      `GET /api/delivery/${id}`,
    ]);
    expect(requests[1].body).toEqual({ issueKey: "ACME-2291" });
    expect(requests[2].body).toEqual({ repos: ["core", "web"] });
    expect(output).toEqual([
      "Imported ACME-2291 from Jira: Add Shopify refund reason to summary sync",
      "Repositories of ACME-2291: core, web.",
      "Started RESEARCH of ACME-2291 on core, web.",
      "Watch it with `cruise watch ACME-2291`.",
    ]);
  });

  describe("an import answered late", () => {
    const notFound = () => jsonResponse(404, { message: "Delivery task not found: ACME-2291", errors: null });

    it("carries on as after an import answered in time when the portal has the task after all", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", notFound, at({ phase: "RESEARCH", phaseStatus: "PENDING" }));
      answer("POST", "/api/delivery/create", gatewayTimeout);
      answer("POST", `/api/delivery/${id}/start-phase`, at({ phase: "RESEARCH", phaseStatus: "PENDING" }));
      answer("GET", `/api/delivery/${id}`, at({ phase: "RESEARCH", phaseStatus: "RUNNING" }));

      await cruise("run", "ACME-2291", "--no-watch");

      expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
        "GET /api/delivery/by-key/ACME-2291",
        "POST /api/delivery/create",
        "GET /api/delivery/by-key/ACME-2291",
        `POST /api/delivery/${id}/start-phase`,
        `GET /api/delivery/${id}`,
      ]);
      expect(output).toEqual([
        "Imported ACME-2291 from Jira: Add Shopify refund reason to summary sync",
        "Repositories from Jira: core, web.",
        "Started RESEARCH of ACME-2291 on core, web.",
        "Watch it with `cruise watch ACME-2291`.",
      ]);
    });

    it("is unconfirmed when the portal has no task for the key yet: it imports in one transaction", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", notFound);
      answer("POST", "/api/delivery/create", gatewayTimeout);

      await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow(importMessage);
      expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
        "GET /api/delivery/by-key/ACME-2291",
        "POST /api/delivery/create",
        "GET /api/delivery/by-key/ACME-2291",
      ]);
      expect(output).toEqual([]);
    });

    it("may still be in progress when the look-up fails too", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", notFound, unreachable);
      answer("POST", "/api/delivery/create", gatewayTimeout);

      await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow(importMessage);
      expect(output).toEqual([]);
    });

    it("is not an import Jira refused through the portal's own 502, which is reported as is, without a look-up", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", notFound);
      answer("POST", "/api/delivery/create", jiraRefused);

      await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow("502 Jira: Issue does not exist or you do not have permission to see it.");
      expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", "POST /api/delivery/create"]);
    });

    it("passes a refused sign-in on the look-up through", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", notFound, unauthorized);
      answer("POST", "/api/delivery/create", gatewayTimeout);

      await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toMatchObject({
        message: "https://portal.test refused CRUISE_TOKEN (401).",
        exitCode: 2,
      });
    });

    it("is not an import the portal refused, which is reported as is, without a look-up", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", notFound);
      answer("POST", "/api/delivery/create", () => jsonResponse(400, { message: "Cannot create delivery task for Epic (ACME-2291)" }));

      await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow("400 Cannot create delivery task for Epic (ACME-2291)");
      expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", "POST /api/delivery/create"]);
    });
  });

  it("asks for --repo when a task has no repositories", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING", repoTargets: [] }));
    answer("GET", "/api/delivery/repos/available", () => jsonResponse(200, ["core", "web", "accounting"]));

    await expect(cruise("run", "ACME-2291")).rejects.toThrow("ACME-2291 has no repositories. Choose them with --repo: core, web, accounting.");
  });

  it("asks for --repo without naming them when the repositories to choose from cannot be read", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING", repoTargets: [] }));
    answer("GET", "/api/delivery/repos/available", () => jsonResponse(503, { message: "Service Unavailable" }));

    await expect(cruise("run", "ACME-2291")).rejects.toMatchObject({ message: "ACME-2291 has no repositories. Choose them with --repo." });
  });

  it("never replaces the repositories of a task", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));

    await expect(cruise("run", "ACME-2291", "--repo", "accounting")).rejects.toThrow(
      "ACME-2291 already targets core, web. Change its repositories in the portal: removing one closes its pull request.",
    );
    expect(requests).toHaveLength(1);
  });

  it("continues a failed run with --retry", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "FAILED" }));
    answer("POST", `/api/delivery/${id}/continue`, at({ phaseStatus: "RUNNING" }));
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "RUNNING" }));

    await cruise("run", "ACME-2291", "--retry", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toContain(`POST /api/delivery/${id}/continue`);
    expect(output[0]).toBe("Continuing IMPLEMENT of ACME-2291.");
  });

  it("says the portal is preparing the workspaces of a start it answered at once", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, at({ preparingSince }));
    answer("GET", `/api/delivery/${id}`, at({ preparingSince }));

    await cruise("run", "ACME-2291", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/start-phase`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual([
      "Starting IMPLEMENT of ACME-2291 on core, web; the portal is preparing the workspaces.",
      "Watch it with `cruise watch ACME-2291`.",
    ]);
  });

  it("says the portal is preparing the workspace of a continue it answered at once", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "FAILED" }));
    answer("POST", `/api/delivery/${id}/continue`, at({ preparingSince }));
    answer("GET", `/api/delivery/${id}`, at({ preparingSince }));

    await cruise("run", "ACME-2291", "--retry", "--no-watch");

    expect(output).toEqual(["Continuing IMPLEMENT of ACME-2291; the portal is preparing the workspace.", "Watch it with `cruise watch ACME-2291`."]);
  });

  describe("a start that has failed by the time the task is read again", () => {
    const failedMessage = "Starting IMPLEMENT of ACME-2291 failed; the end of its log says why (`cruise watch ACME-2291`).";

    // The portal answers a start before preparing it, and a preparation that fails at once leaves the phase
    // FAILED with the reason in its log before the CLI looks again.
    it("is reported, with exit code 1, instead of a start", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
      answer("POST", `/api/delivery/${id}/start-phase`, at({ preparingSince }));
      answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "FAILED" }));

      await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toMatchObject({ message: failedMessage, exitCode: 1 });
      expect(output).toEqual([]);
    });

    it("is reported without watching it, when run would watch", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
      answer("POST", `/api/delivery/${id}/start-phase`, at({ preparingSince }));
      answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "FAILED" }));

      await expect(cruise("run", "ACME-2291")).rejects.toMatchObject({ message: failedMessage, exitCode: 1 });
      expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
        "GET /api/delivery/by-key/ACME-2291",
        `POST /api/delivery/${id}/start-phase`,
        `GET /api/delivery/${id}`,
      ]);
      expect(output).toEqual([]);
    });

    it("is reported for a continue too", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "FAILED" }));
      answer("POST", `/api/delivery/${id}/continue`, at({ preparingSince }));
      answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "FAILED" }));

      await expect(cruise("run", "ACME-2291", "--retry", "--no-watch")).rejects.toMatchObject({
        message: "Continuing IMPLEMENT of ACME-2291 failed; the end of its log says why (`cruise watch ACME-2291`).",
        exitCode: 1,
      });
    });

    it("prints the failed task as one JSON document with --json before the error", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
      answer("POST", `/api/delivery/${id}/start-phase`, at({ preparingSince }));
      answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "FAILED" }));

      await expect(cruise("--json", "run", "ACME-2291", "--no-watch")).rejects.toThrow(failedMessage);
      expect(JSON.parse(output.join("\n"))).toMatchObject({ phaseStatus: "FAILED" });
    });
  });

  it("prints the re-read task, still being prepared, as one JSON document with --json", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, at({ preparingSince }));
    answer("GET", `/api/delivery/${id}`, at({ preparingSince }));

    await cruise("--json", "run", "ACME-2291", "--no-watch");

    expect(JSON.parse(output.join("\n"))).toMatchObject({ phaseStatus: "RUNNING", preparingSince });
  });

  it("reports a done task without an error", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "DONE", phaseStatus: "COMPLETED" }));

    await cruise("run", "ACME-2291");

    expect(output).toEqual(["ACME-2291 is done; there is nothing to run."]);
  });

  it("refuses before giving repositories to a task it will not start", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "WAITING_APPROVAL", repoTargets: [] }));
    answer("PUT", `/api/delivery/${id}/repos`, at({}));

    await expect(cruise("run", "ACME-2291", "--repo", "core")).rejects.toThrow(
      "IMPLEMENT of ACME-2291 is waiting for approval. Approve it with `cruise approve ACME-2291 --run-next`.",
    );
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291"]);
  });

  it("attaches to a phase the portal is handing over to its next repository instead of pointing at approve", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 0, lastActivityAt: ago(10_000) }));

    await cruise("run", "ACME-2291", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291"]);
    expect(output).toEqual(["IMPLEMENT of ACME-2291 is moving on to its next repository.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("a start answered by the proxy's 504 carries on when the task now runs", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "RUNNING" }));

    await cruise("run", "ACME-2291", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/start-phase`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual(["The portal did not confirm the start; IMPLEMENT of ACME-2291 may still be starting.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("a start whose answer is cut off by a dropped connection carries on like a late one when the task now runs", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, () =>
      Object.assign(jsonResponse(200, task({ phaseStatus: "PENDING" })), { text: () => Promise.reject(new TypeError("terminated")) }),
    );
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "RUNNING" }));

    await cruise("run", "ACME-2291", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/start-phase`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual(["The portal did not confirm the start; IMPLEMENT of ACME-2291 may still be starting.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("a start the CLI stopped waiting for is an error while the task is still pending: the start never landed", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, () => {
      throw Object.assign(new Error("The operation was aborted due to timeout"), { name: "TimeoutError" });
    });
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "PENDING" }));

    await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow();
    expect(output).toEqual([]);
  });

  it("a continue answered by a 502 may still be starting while the task shows FAILED", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "FAILED" }));
    answer("POST", `/api/delivery/${id}/continue`, badGateway);
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "FAILED" }));

    await expect(cruise("run", "ACME-2291", "--retry", "--no-watch")).rejects.toThrow(startingMessage);
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/continue`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual([]);
  });

  it("a start from FAILED answered by nginx's 504 page may still be starting while the task shows FAILED", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "FAILED" }));
    answer("POST", `/api/delivery/${id}/start-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "FAILED" }));

    await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow(startingMessage);
    expect(output).toEqual([]);
  });

  it("a start the portal refused with its own 502 is reported as is, without a re-read", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, jiraRefused);

    await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow("502 Jira: Issue does not exist or you do not have permission to see it.");
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", `POST /api/delivery/${id}/start-phase`]);
    expect(output).toEqual([]);
  });

  it("a start answered late fails as it did when the task shows neither running, pending nor failed", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 1 }));

    await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow("504 Gateway Time-out");
  });

  it("a start answered late may still be starting when the task cannot be re-read either", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, unreachable);

    await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow(startingMessage);
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/start-phase`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual([]);
  });

  it("a start answered late passes a refused sign-in on the re-read through", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "PENDING" }));
    answer("POST", `/api/delivery/${id}/start-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, unauthorized);

    await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toMatchObject({
      message: "https://portal.test refused CRUISE_TOKEN (401).",
      exitCode: 2,
    });
  });

  it("reports a done task without repositories as done, not as missing repositories", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "DONE", phaseStatus: "COMPLETED", repoTargets: [] }));

    await cruise("run", "ACME-2291");

    expect(output).toEqual(["ACME-2291 is done; there is nothing to run."]);
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291"]);
  });
});

describe("cruise approve", () => {
  /** Waiting for approval with the last of its two repositories done; index 0 would be between the two. */
  const finished = (phase: string) => at({ phase, phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 1 });

  it("approves and starts the next phase with --run-next", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=true`, at({ phase: "IMPLEMENT", phaseStatus: "RUNNING" }));

    await cruise("approve", "ACME-2291", "--run-next");

    expect(output).toEqual(["Approved PLAN of ACME-2291. Now IMPLEMENT · RUNNING."]);
  });

  it("says an approved review is being handed over to QA", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("REVIEW"));
    answer(
      "POST",
      `/api/delivery/${id}/advance?autoStart=false`,
      at({
        phase: "REVIEW",
        phaseStatus: "RUNNING",
        jiraHandover: { state: "RUNNING", startedAt: "2026-10-02T11:30:00Z", finishedAt: null, error: null },
      }),
    );

    await cruise("approve", "ACME-2291");

    expect(output).toEqual([
      "Approved REVIEW of ACME-2291 — handing over to QA: the hand-over fields are being worked out; the task moves on once they are on the Jira issue.",
    ]);
  });

  it("reports a QA hand-over that failed at once, with its reason, instead of an approval; under --json after the task", async () => {
    const failedAtOnce = at({
      phase: "REVIEW",
      phaseStatus: "WAITING_APPROVAL",
      currentRepoIndex: 1,
      jiraHandover: {
        state: "FAILED",
        startedAt: "2026-10-02T11:30:00Z",
        finishedAt: "2026-10-02T11:30:01Z",
        error: "the hand-over could not start: no session slot is free",
      },
    });
    const failure =
      "The QA hand-over of ACME-2291 failed: the hand-over could not start: no session slot is free — REVIEW waits for approval. Retry it with `cruise approve ACME-2291`, or fill the fields in by hand on the card.";
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("REVIEW"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=false`, failedAtOnce);

    await expect(cruise("approve", "ACME-2291")).rejects.toMatchObject({ message: failure, exitCode: 1 });
    expect(output).toEqual([]);

    await expect(cruise("--json", "approve", "ACME-2291")).rejects.toThrow(failure);
    expect(JSON.parse(output.join("\n"))).toMatchObject({ phase: "REVIEW", jiraHandover: { state: "FAILED" } });
  });

  it("says the next phase is being prepared when the portal answered the approval before preparing it", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=true`, at({ phase: "IMPLEMENT", phaseStatus: "RUNNING", preparingSince }));

    await cruise("approve", "ACME-2291", "--run-next");

    expect(output).toEqual(["Approved PLAN of ACME-2291. Now IMPLEMENT · RUNNING · preparing."]);
  });

  it("refuses --run-next in REVIEW without calling the portal", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "REVIEW", phaseStatus: "WAITING_APPROVAL" }));

    await expect(cruise("approve", "ACME-2291", "--run-next")).rejects.toThrow("--run-next is only available in RESEARCH, DESIGN, PLAN and IMPLEMENT.");
    expect(requests).toHaveLength(1);
  });

  it("reports a next phase that did not start", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=true`, at({ phase: "IMPLEMENT", phaseStatus: "PENDING" }));

    await expect(cruise("approve", "ACME-2291", "--run-next")).rejects.toThrow("IMPLEMENT of ACME-2291 did not start; see `cruise status ACME-2291`.");
  });

  it("reports a next phase whose start failed, as an external hand-off that fails leaves it", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=true`, at({ phase: "IMPLEMENT", phaseStatus: "FAILED" }));

    await expect(cruise("approve", "ACME-2291", "--run-next")).rejects.toThrow("IMPLEMENT of ACME-2291 did not start; see `cruise status ACME-2291`.");
    expect(output).toEqual(["Approved PLAN of ACME-2291. Now IMPLEMENT · FAILED."]);
  });

  it("an approval answered by the proxy's 504 went through when the task has moved on", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=true`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phase: "IMPLEMENT", phaseStatus: "RUNNING" }));

    await cruise("approve", "ACME-2291", "--run-next");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/advance?autoStart=true`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual(["Approved PLAN of ACME-2291. Now IMPLEMENT · RUNNING."]);
  });

  it("an approval answered late, with the task still in the approved phase, may still be in progress", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=false`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, finished("PLAN"));

    await expect(cruise("approve", "ACME-2291")).rejects.toThrow(approvalMessage);
    expect(output).toEqual([]);
  });

  it("an approval answered late may still be in progress when the task cannot be re-read either", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=true`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, unreachable);

    await expect(cruise("approve", "ACME-2291", "--run-next")).rejects.toThrow(approvalMessage);
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/advance?autoStart=true`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual([]);
  });

  it("an approval answered late passes a refused sign-in on the re-read through", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=false`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, unauthorized);

    await expect(cruise("approve", "ACME-2291")).rejects.toMatchObject({ message: "https://portal.test refused CRUISE_TOKEN (401).", exitCode: 2 });
  });

  it("an approval the portal refuses is reported as is, without a re-read", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=false`, () => jsonResponse(409, { message: "Cannot advance: current phase status is RUNNING" }));

    await expect(cruise("approve", "ACME-2291")).rejects.toThrow("409 Cannot advance: current phase status is RUNNING");
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", `POST /api/delivery/${id}/advance?autoStart=false`]);
  });

  it("refuses while the portal hands a phase over to its next repository, without calling the portal", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "IMPLEMENT", phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 0, lastActivityAt: ago(10_000) }));

    await expect(cruise("approve", "ACME-2291", "--run-next")).rejects.toThrow(
      "IMPLEMENT of ACME-2291 is between repositories; approve once the whole phase has finished (`cruise watch ACME-2291`).",
    );
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291"]);
  });

  describe("judges the hand-over by the portal's clock, which its answers carry, not by this machine's", () => {
    /** The task between two repositories, its session ended `endedAgo` ms before the local clock, read from a portal whose clock is `portalAhead` ms ahead. */
    const between = (endedAgo: number, portalAhead: number) => () =>
      jsonResponse(200, task({ phase: "IMPLEMENT", phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 0, lastActivityAt: ago(endedAgo) }), {
        date: new Date(Date.now() + portalAhead).toUTCString(),
      });

    it("refuses when the session ended two minutes ago by the portal's clock, ten by the local one", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", between(600_000, -480_000));

      await expect(cruise("approve", "ACME-2291")).rejects.toThrow("IMPLEMENT of ACME-2291 is between repositories");
      expect(requests).toHaveLength(1);
    });

    it("approves when the session ended six minutes ago by the portal's clock, one by the local one", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", between(60_000, 300_000));
      answer("POST", `/api/delivery/${id}/advance?autoStart=false`, at({ phase: "REVIEW", phaseStatus: "PENDING" }));

      await cruise("approve", "ACME-2291");

      expect(output).toEqual(["Approved IMPLEMENT of ACME-2291. Now REVIEW · PENDING."]);
    });
  });

  it.each([
    ["stopped ten minutes ago", ago(600_000)],
    ["is of unknown age", null],
  ])("approves between two repositories when the hand-over %s, as the card does", async (_, lastActivityAt) => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "IMPLEMENT", phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 0, lastActivityAt }));
    answer("POST", `/api/delivery/${id}/advance?autoStart=false`, at({ phase: "REVIEW", phaseStatus: "PENDING" }));

    await cruise("approve", "ACME-2291");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", `POST /api/delivery/${id}/advance?autoStart=false`]);
    expect(output).toEqual(["Approved IMPLEMENT of ACME-2291. Now REVIEW · PENDING."]);
  });

  it("prints the approved task as one JSON document with --json", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("IMPLEMENT"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=false`, at({ phase: "REVIEW", phaseStatus: "PENDING" }));

    await cruise("--json", "approve", "ACME-2291");

    expect(JSON.parse(output.join("\n"))).toMatchObject({ phase: "REVIEW", phaseStatus: "PENDING" });
  });

  it("approve --watch in REVIEW approves without starting anything, then watches", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("REVIEW"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=false`, at({ phase: "PREPARATION", phaseStatus: "WAITING_APPROVAL" }));
    answer("GET", `/api/delivery/${id}/log`, () => jsonResponse(200, { log: "" }));

    await cruise("approve", "ACME-2291", "--watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toContain(`POST /api/delivery/${id}/advance?autoStart=false`);
    expect(output).toContain("Approved REVIEW of ACME-2291. Now PREPARATION · WAITING_APPROVAL.");
    expect(output).toContain("ACME-2291 is ready for QA. QA starts it.");
    expect(process.exitCode).toBe(0);
  });

  it("under --json, prints the approved task before the did-not-start error", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", finished("PLAN"));
    answer("POST", `/api/delivery/${id}/advance?autoStart=true`, at({ phase: "IMPLEMENT", phaseStatus: "PENDING" }));

    await expect(cruise("--json", "approve", "ACME-2291", "--run-next")).rejects.toThrow("IMPLEMENT of ACME-2291 did not start; see `cruise status ACME-2291`.");

    expect(output).toHaveLength(1);
    expect(JSON.parse(output.join("\n"))).toMatchObject({ phase: "IMPLEMENT", phaseStatus: "PENDING" });
  });
});

describe("cruise new", () => {
  const made = (...repos: string[]) => () =>
    jsonResponse(
      201,
      task({
        issueKey: "CRU-7",
        summary: "Export invoices as CSV",
        phase: "RESEARCH",
        phaseStatus: "PENDING",
        repoTargets: repos.map((repo) => ({ ...task().repoTargets[1], repo })),
      }),
    );

  it("takes --repo one repository at a time, so a title after it stays the title", async () => {
    answer("POST", "/api/delivery/tasks", made("core"));

    await cruise("new", "-r", "core", "Export invoices as CSV");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["POST /api/delivery/tasks"]);
    expect(requests[0].body).toMatchObject({ title: "Export invoices as CSV", repos: ["core"] });
    expect(output).toEqual(['Made CRU-7 — "Export invoices as CSV" in core.', "Start it with `cruise run CRU-7`."]);
  });

  it("takes --repo again for each further repository", async () => {
    answer("POST", "/api/delivery/tasks", made("core", "web"));

    await cruise("new", "--repo", "core", "Export invoices as CSV", "-r", "web");

    expect(requests[0].body).toMatchObject({ title: "Export invoices as CSV", repos: ["core", "web"] });
  });

  it("says the task was made, and how to give it repositories, when the ones to pick from cannot be read", async () => {
    answer("POST", "/api/delivery/tasks", made());
    answer("GET", "/api/delivery/repos/available", () => jsonResponse(503, { message: "Service Unavailable" }));

    await cruise("new", "Export invoices as CSV");

    expect(output).toEqual([
      'Made CRU-7 — "Export invoices as CSV", with no repositories yet.',
      "Start it with `cruise run CRU-7 --repo <name>`, or pick them on its card.",
    ]);
  });
});

describe("cruise watch", () => {
  it("prints the header and the done line for a done task", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "DONE", phaseStatus: "COMPLETED" }));
    answer("GET", `/api/delivery/${id}/log`, () => jsonResponse(200, { log: "" }));

    await cruise("watch", "ACME-2291");

    expect(output).toEqual(["Watching ACME-2291 · DONE · COMPLETED · Ctrl+C stops watching, not the task", "ACME-2291 is done."]);
    expect(process.exitCode).toBe(0);
  });

  it("rejects a --lines value that is not a whole number", async () => {
    await expect(cruise("watch", "ACME-2291", "--lines", "abc")).rejects.toThrow("--lines must be a whole number, 0 or more");
  });
});

describe("cruise stop", () => {
  const retryHint = "Continue it with `cruise run ACME-2291 --retry`, or start it over with `cruise run ACME-2291`.";
  const stillRuns = "Check with `cruise status ACME-2291` and stop it again if it still runs.";

  it("stops a running phase and says what comes next", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "RUNNING" }));
    answer("POST", `/api/delivery/${id}/stop-phase`, at({ phaseStatus: "FAILED" }));

    await cruise("stop", "acme-2291");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", `POST /api/delivery/${id}/stop-phase`]);
    expect(output).toEqual(["Stopped IMPLEMENT of ACME-2291.", retryHint]);
  });

  it("stops a QA rework and points at cruise changes", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "TESTING", phaseStatus: "RUNNING" }));
    answer("POST", `/api/delivery/${id}/stop-phase`, at({ phase: "TESTING", phaseStatus: "FAILED" }));

    await cruise("stop", "ACME-2291");

    expect(output).toEqual(["Stopped TESTING of ACME-2291.", "Run the QA rework again with `cruise changes ACME-2291`."]);
  });

  it("has nothing to stop when nothing runs, and sends nothing", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 1 }));

    await cruise("stop", "ACME-2291");

    expect(requests).toHaveLength(1);
    expect(output).toEqual(["Nothing to stop: IMPLEMENT of ACME-2291 is WAITING_APPROVAL."]);
    expect(process.exitCode).toBeUndefined();
  });

  it("prints the task under --json when there is nothing to stop", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "DONE", phaseStatus: "COMPLETED" }));

    await cruise("--json", "stop", "ACME-2291");

    expect(JSON.parse(output.join("\n"))).toMatchObject({ phase: "DONE" });
  });

  it("refuses while the portal hands the phase over to its next repository", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 0, lastActivityAt: ago(10_000) }));

    await expect(cruise("stop", "ACME-2291")).rejects.toThrow(
      "IMPLEMENT of ACME-2291 is moving on to its next repository; stop it once the next session has started (`cruise watch ACME-2291`).",
    );
    expect(requests).toHaveLength(1);
  });

  it("prints the stopped task under --json", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "RUNNING" }));
    answer("POST", `/api/delivery/${id}/stop-phase`, at({ phaseStatus: "FAILED" }));

    await cruise("--json", "stop", "ACME-2291");

    expect(JSON.parse(output.join("\n"))).toMatchObject({ phaseStatus: "FAILED" });
  });

  it("a stop answered by the proxy's 504 went through when the task is FAILED now", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "RUNNING" }));
    answer("POST", `/api/delivery/${id}/stop-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "FAILED" }));

    await cruise("stop", "ACME-2291");

    expect(output).toEqual(["The portal did not confirm the stop, but IMPLEMENT of ACME-2291 is FAILED now.", retryHint]);
  });

  it("a stop answered late, with the task still running, says so rather than stopping again", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "RUNNING" }));
    answer("POST", `/api/delivery/${id}/stop-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "RUNNING" }));

    await expect(cruise("stop", "ACME-2291")).rejects.toThrow(`The portal did not confirm the stop; IMPLEMENT of ACME-2291 is still RUNNING. ${stillRuns}`);
    expect(requests.filter((r) => r.method === "POST")).toHaveLength(1);
  });

  it("a stop answered late, whose re-read fails too, may not have happened", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "RUNNING" }));
    answer("POST", `/api/delivery/${id}/stop-phase`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, unreachable);

    await expect(cruise("stop", "ACME-2291")).rejects.toThrow(`The portal did not confirm the stop of IMPLEMENT of ACME-2291. ${stillRuns}`);
  });
});

describe("cruise changes", () => {
  const waiting = (extra: Partial<DeliveryTaskResponse> = {}) => at({ phase: "PLAN", phaseStatus: "WAITING_APPROVAL", currentRepoIndex: 1, ...extra });
  const asked = (comment: string, phase = "PLAN") => ({ phase, author: "kate@acme.example", comment, createdAt: "2026-10-06T10:00:00Z", repos: null });
  const feedback = "Handle the empty list";

  it("runs a waiting phase again with the feedback, in the repositories named", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", waiting());
    answer("POST", `/api/delivery/${id}/request-changes`, at({ phase: "PLAN", preparingSince }));
    answer("GET", `/api/delivery/${id}`, at({ phase: "PLAN", preparingSince }));

    await cruise("changes", "ACME-2291", "-m", feedback, "--repo", "core", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/request-changes`,
      `GET /api/delivery/${id}`,
    ]);
    expect(requests[1].body).toEqual({ comment: feedback, repos: ["core"] });
    expect(output).toEqual(["Requested changes on PLAN of ACME-2291 in core; the portal is preparing the workspaces.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("reads the feedback from a file and sends no scope when every repository is named", async () => {
    const path = join(dir, "feedback.md");
    await writeFile(path, `${feedback}\n`);
    answer("GET", "/api/delivery/by-key/ACME-2291", waiting());
    answer("POST", `/api/delivery/${id}/request-changes`, at({ phase: "PLAN" }));
    answer("GET", `/api/delivery/${id}`, at({ phase: "PLAN" }));

    await cruise("changes", "ACME-2291", "-F", path, "--repo", "core", "--repo", "web", "--no-watch");

    expect(requests[1].body).toEqual({ comment: feedback });
    expect(output[0]).toBe("Requested changes on PLAN of ACME-2291.");
  });

  it("refuses a repository the task does not have, without sending anything", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", waiting());

    await expect(cruise("changes", "ACME-2291", "-m", feedback, "--repo", "api")).rejects.toThrow("ACME-2291 has no repository api. Its repositories: core, web.");
    expect(requests).toHaveLength(1);
  });

  it("refuses a running phase, and feedback too short, without sending anything", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "RUNNING" }));
    await expect(cruise("changes", "ACME-2291", "-m", feedback)).rejects.toThrow(
      "A session is running on IMPLEMENT of ACME-2291; request changes once it has finished (`cruise watch ACME-2291`), or stop it first (`cruise stop ACME-2291`).",
    );

    answer("GET", "/api/delivery/by-key/ACME-2291", waiting());
    await expect(cruise("changes", "ACME-2291", "-m", "fix")).rejects.toThrow('Say what must change: -m "<text>" or -F <file>, at least 5 characters.');

    expect(requests.every((r) => r.method === "GET")).toBe(true);
  });

  it("reports a run that failed at once, printing the task first under --json", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", waiting());
    answer("POST", `/api/delivery/${id}/request-changes`, at({ phase: "PLAN" }));
    answer("GET", `/api/delivery/${id}`, at({ phase: "PLAN", phaseStatus: "FAILED" }));

    await expect(cruise("--json", "changes", "ACME-2291", "-m", feedback)).rejects.toThrow(
      "Requesting changes on PLAN of ACME-2291 failed; the end of its log says why (`cruise watch ACME-2291`).",
    );
    expect(JSON.parse(output.join("\n"))).toMatchObject({ phaseStatus: "FAILED" });
  });

  it("a request answered by the proxy's 504 arrived when the history has one more entry with its text", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", waiting({ feedbackHistory: [asked(feedback)] }));
    answer("POST", `/api/delivery/${id}/request-changes`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phase: "PLAN", feedbackHistory: [asked(feedback), asked(feedback)] }));

    await cruise("changes", "ACME-2291", "-m", feedback, "--no-watch");

    expect(requests.filter((r) => r.method === "POST")).toHaveLength(1);
    expect(output).toEqual(["The portal did not confirm the request, but PLAN of ACME-2291 is re-running with your changes.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("a request answered late that left no trace is not sent again", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", waiting({ feedbackHistory: [asked(feedback)] }));
    answer("POST", `/api/delivery/${id}/request-changes`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, waiting({ feedbackHistory: [asked(feedback)] }));

    await expect(cruise("changes", "ACME-2291", "-m", feedback)).rejects.toThrow(
      "The portal did not confirm the changes for PLAN of ACME-2291; nothing shows they arrived. Check with `cruise status ACME-2291` before sending them again.",
    );
    expect(requests.filter((r) => r.method === "POST")).toHaveLength(1);
  });

  describe("in a QA phase", () => {
    const testing = (extra: Partial<DeliveryTaskResponse> = {}) => at({ phase: "TESTING", phaseStatus: "WAITING_APPROVAL", ...extra });

    it("applies the latest Jira comments to the pull requests when no feedback is given", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", testing());
      answer("POST", `/api/delivery/${id}/qa-rework`, () => jsonResponse(200, { started: true }));
      answer("GET", `/api/delivery/${id}`, testing({ phaseStatus: "RUNNING" }));

      await cruise("changes", "ACME-2291", "--no-watch");

      expect(requests[1]).toMatchObject({ method: "POST", path: `/api/delivery/${id}/qa-rework`, body: {} });
      expect(output).toEqual(["Applying the latest Jira comments to the pull requests of ACME-2291.", "Watch it with `cruise watch ACME-2291`."]);
    });

    it("applies your changes in the repositories named", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", testing());
      answer("POST", `/api/delivery/${id}/qa-rework`, () => jsonResponse(200, { started: true }));
      answer("GET", `/api/delivery/${id}`, testing({ phaseStatus: "RUNNING" }));

      await cruise("changes", "ACME-2291", "-m", "Fix the date format", "--repo", "web", "--no-watch");

      expect(requests[1].body).toEqual({ comment: "Fix the date format", repos: ["web"] });
      expect(output[0]).toBe("Applying your changes to the pull requests of ACME-2291 in web.");
    });

    it("says when no session started", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", testing());
      answer("POST", `/api/delivery/${id}/qa-rework`, () => jsonResponse(200, { started: false }));

      await expect(cruise("changes", "ACME-2291")).rejects.toThrow(
        "The portal did not start the QA rework of ACME-2291: no repository in scope has a pull request, or no session slot is free.",
      );
    });

    it("passes the portal's refusal through", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", testing());
      answer("POST", `/api/delivery/${id}/qa-rework`, () => jsonResponse(409, { message: "Nothing to rework from — add a comment" }));

      await expect(cruise("changes", "ACME-2291")).rejects.toThrow("409 Nothing to rework from — add a comment");
    });

    it("a QA rework answered late runs when the task runs now and did not before", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", testing());
      answer("POST", `/api/delivery/${id}/qa-rework`, gatewayTimeout);
      answer("GET", `/api/delivery/${id}`, testing({ phaseStatus: "RUNNING" }));

      await cruise("changes", "ACME-2291", "--no-watch");

      expect(output).toEqual(["The portal did not confirm the QA rework, but a session is running on TESTING of ACME-2291.", "Watch it with `cruise watch ACME-2291`."]);
    });

    it("a QA rework answered late that left no trace may still be starting", async () => {
      answer("GET", "/api/delivery/by-key/ACME-2291", testing());
      answer("POST", `/api/delivery/${id}/qa-rework`, gatewayTimeout);
      answer("GET", `/api/delivery/${id}`, testing());

      await expect(cruise("changes", "ACME-2291")).rejects.toThrow(
        "The portal did not confirm the QA rework of ACME-2291; it may still be starting. Check with `cruise status ACME-2291` before sending it again.",
      );
    });
  });
});

describe("cruise rework", () => {
  const original = { ...terminal };
  const review = (extra: Partial<DeliveryTaskResponse> = {}) => at({ phase: "REVIEW", phaseStatus: "WAITING_APPROVAL", ...extra });
  const log = (text: string) => () => jsonResponse(200, { log: text });
  const marker = "--- FULL REWORK from IMPLEMENT by kate@acme.example ---\n";
  const uncertain =
    "The portal did not confirm the full rework of ACME-2291; it may still be in progress. Check with `cruise status ACME-2291` in a minute — running it again would throw the new attempt away too.";
  /** A terminal on which `lines` are typed. */
  const typing = (...lines: string[]) => Object.assign(terminal, { interactive: () => true, input: Readable.from(lines), output: new PassThrough() });

  afterEach(() => {
    Object.assign(terminal, original);
  });

  it("asks for the key, starts the task over and says where", async () => {
    typing("ACME-2291\n");
    answer("GET", "/api/delivery/by-key/ACME-2291", review());
    answer("GET", `/api/delivery/${id}/log`, log("old log\n"));
    answer("POST", `/api/delivery/${id}/full-rework`, () => jsonResponse(200, { warnings: [] }));
    answer("GET", `/api/delivery/${id}`, at({ phase: "IMPLEMENT", phaseStatus: "RUNNING", preparingSince }));

    await cruise("rework", "ACME-2291", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `GET /api/delivery/${id}/log`,
      `POST /api/delivery/${id}/full-rework`,
      `GET /api/delivery/${id}`,
    ]);
    expect(requests[2].body).toEqual({ fromPhase: "IMPLEMENT" });
    expect(errors).toEqual([
      "Full rework of ACME-2291 from IMPLEMENT (now REVIEW · WAITING_APPROVAL):",
      "  core: pull request https://github.com/acme-org/core/pull/8841 closed, branch feature/ACME-2291 deleted",
      "  web: branch feature/ACME-2291 deleted",
      "  Kept: the documents of RESEARCH, PLAN",
      "  Thrown away: the documents of IMPLEMENT and every later phase, and the task's log",
    ]);
    expect(output).toEqual(["Started ACME-2291 over from IMPLEMENT; the portal is preparing the workspaces.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("sends the phase, the guidance and the scope, and asks nothing with --yes", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", review());
    answer("GET", `/api/delivery/${id}/log`, log(""));
    answer("POST", `/api/delivery/${id}/full-rework`, () => jsonResponse(200, { warnings: [] }));
    answer("GET", `/api/delivery/${id}`, at({ phase: "PLAN", phaseStatus: "RUNNING" }));

    await cruise("rework", "ACME-2291", "--from", "plan", "-m", "Use the queue", "--repo", "core", "--yes", "--no-watch");

    expect(requests[2].body).toEqual({ fromPhase: "PLAN", comment: "Use the queue", repos: ["core"] });
    expect(errors).toEqual([]);
    expect(output[0]).toBe("Started ACME-2291 over from PLAN in core.");
  });

  it("does nothing when the key is not typed", async () => {
    typing("y\n");
    answer("GET", "/api/delivery/by-key/ACME-2291", review());

    await expect(cruise("rework", "ACME-2291")).rejects.toThrow("Full rework of ACME-2291 cancelled.");
    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291"]);
  });

  it("without a terminal, says what would go and asks for --yes", async () => {
    Object.assign(terminal, { interactive: () => false });
    answer("GET", "/api/delivery/by-key/ACME-2291", review());

    await expect(cruise("rework", "ACME-2291")).rejects.toThrow("Full rework deletes pull requests and branches; confirm it with --yes.");
    expect(errors[0]).toBe("Full rework of ACME-2291 from IMPLEMENT (now REVIEW · WAITING_APPROVAL):");
    expect(requests).toHaveLength(1);
  });

  it("refuses -F - without --yes before reading anything", async () => {
    await expect(cruise("rework", "ACME-2291", "-F", "-")).rejects.toThrow("-F - reads the guidance from stdin, which leaves nothing to confirm with; add --yes.");
    expect(requests).toEqual([]);
  });

  it("refuses a phase the task cannot start over from", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", review());

    await expect(cruise("rework", "ACME-2291", "--from", "REVIEW", "--yes")).rejects.toThrow("ACME-2291 can be started over from: RESEARCH, PLAN, IMPLEMENT.");
    expect(requests).toHaveLength(1);
  });

  it("prints the warnings and reports a relaunch that did not start", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", review());
    answer("GET", `/api/delivery/${id}/log`, log(""));
    answer("POST", `/api/delivery/${id}/full-rework`, () =>
      jsonResponse(200, {
        warnings: ["Could not delete branch feature/ACME-2291 on GitHub: 403", "Relaunch failed: no free session slot — the task is reset to PENDING, use Start"],
      }),
    );
    answer("GET", `/api/delivery/${id}`, at({ phase: "IMPLEMENT", phaseStatus: "PENDING" }));

    await expect(cruise("rework", "ACME-2291", "--yes")).rejects.toThrow(
      "ACME-2291 was reset to IMPLEMENT, but IMPLEMENT did not start again. Start it with `cruise run ACME-2291`.",
    );
    expect(errors).toEqual([
      "Warning: Could not delete branch feature/ACME-2291 on GitHub: 403",
      "Warning: Relaunch failed: no free session slot — the task is reset to PENDING, use Start",
    ]);
  });

  it("prints the started task under --json", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", review());
    answer("GET", `/api/delivery/${id}/log`, log(""));
    answer("POST", `/api/delivery/${id}/full-rework`, () => jsonResponse(200, { warnings: [] }));
    answer("GET", `/api/delivery/${id}`, at({ phase: "IMPLEMENT", phaseStatus: "RUNNING" }));

    await cruise("--json", "rework", "ACME-2291", "--yes", "--no-watch");

    expect(JSON.parse(output.join("\n"))).toMatchObject({ phase: "IMPLEMENT", phaseStatus: "RUNNING" });
  });

  it("a rework answered by the proxy's 504 went through when the task is in the phase and its log starts with the rework's line", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", review());
    answer("GET", `/api/delivery/${id}/log`, log("old log\n"), log(marker));
    answer("POST", `/api/delivery/${id}/full-rework`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phase: "IMPLEMENT", phaseStatus: "RUNNING" }));

    await cruise("rework", "ACME-2291", "--yes", "--no-watch");

    expect(requests.filter((r) => r.method === "POST")).toHaveLength(1);
    expect(output).toEqual([
      "The portal did not confirm the full rework, but ACME-2291 was reset to IMPLEMENT; any warnings it had were lost with the answer.",
      "Watch it with `cruise watch ACME-2291`.",
    ]);
  });

  it("a rework answered late, found reset but not started yet, leaves the relaunch to the watch instead of failing", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", review());
    answer("GET", `/api/delivery/${id}/log`, log("old log\n"), log(marker));
    answer("POST", `/api/delivery/${id}/full-rework`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phase: "IMPLEMENT", phaseStatus: "PENDING" }));

    await cruise("rework", "ACME-2291", "--yes", "--no-watch");

    expect(output).toEqual([
      "The portal did not confirm the full rework, but ACME-2291 was reset to IMPLEMENT; any warnings it had were lost with the answer.",
      "Watch it with `cruise watch ACME-2291`.",
    ]);
  });

  it("a rework answered late is not sent again when nothing shows it happened", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", review());
    answer("GET", `/api/delivery/${id}/log`, log("old log\n"));
    answer("POST", `/api/delivery/${id}/full-rework`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, review());

    await expect(cruise("rework", "ACME-2291", "--yes")).rejects.toThrow(uncertain);
    expect(requests.filter((r) => r.method === "POST")).toHaveLength(1);
  });

  it("a rework answered late stays unconfirmed when the log started with the same line before", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "IMPLEMENT", phaseStatus: "FAILED" }));
    answer("GET", `/api/delivery/${id}/log`, log(marker));
    answer("POST", `/api/delivery/${id}/full-rework`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, at({ phase: "IMPLEMENT", phaseStatus: "RUNNING" }));

    await expect(cruise("rework", "ACME-2291", "--yes")).rejects.toThrow(uncertain);
  });
});

describe("cruise log", () => {
  const archived = (epoch: number, phase: string, reason: string, length: number, archivedAt: string) => ({
    id: `00000000-0000-0000-0000-00000000000${epoch}`,
    phase,
    epoch,
    reason,
    length,
    archivedAt,
  });
  /** As the portal lists them: newest first. */
  const archive = [archived(4, "PLAN", "PHASE_MOVED_ON", 20_400, "2026-10-01T10:30:00Z"), archived(2, "RESEARCH", "PHASE_MOVED_ON", 812, "2026-10-01T09:40:00Z")];
  const current = (log: string) => () => jsonResponse(200, { log, from: 0, length: log.length, epoch: 5 });

  beforeEach(() => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", `/api/delivery/${id}/logs`, () => jsonResponse(200, archive));
  });

  it("prints the current log whole, made safe for a terminal", async () => {
    answer("GET", `/api/delivery/${id}/log`, current("=== SESSION START\n\u001b[31mred\u001b[0m\r\ndone\n"));

    await cruise("log", "acme-2291");

    expect(output).toEqual(["=== SESSION START\nred\ndone"]);
    expect(errors).toEqual([]);
  });

  it("says so on stderr when the log is empty, and prints nothing", async () => {
    answer("GET", `/api/delivery/${id}/log`, current(""));

    await cruise("log", "ACME-2291");

    expect(output).toEqual([]);
    expect(errors).toEqual(["The log of IMPLEMENT of ACME-2291 is empty."]);
  });

  it("prints the portal's answer with --json", async () => {
    answer("GET", `/api/delivery/${id}/log`, current("line\n"));

    await cruise("--json", "log", "ACME-2291");

    expect(JSON.parse(output.join("\n"))).toEqual({ log: "line\n", from: 0, length: 5, epoch: 5 });
  });

  it("lists the archive from the oldest, the current log last", async () => {
    await cruise("log", "ACME-2291", "--list");

    expect(output.join("\n").split("\n")).toEqual([
      "#  PHASE      WHY       ARCHIVED              SIZE",
      "1  RESEARCH   moved on  2026-10-01 09:40 UTC  812 chars",
      "2  PLAN       moved on  2026-10-01 10:30 UTC  20K chars",
      "   IMPLEMENT  current",
    ]);
  });

  it("says when there is nothing archived", async () => {
    answer("GET", `/api/delivery/${id}/logs`, () => jsonResponse(200, []));

    await cruise("log", "ACME-2291", "--list");

    expect(output).toEqual(["ACME-2291 has no archived logs; its current log is IMPLEMENT's (`cruise log ACME-2291`)."]);
  });

  it.each([["2"], ["00000000-0000-0000-0000-000000000004"]])("prints archived log %s and says on stderr which it is", async (which) => {
    answer("GET", `/api/delivery/${id}/logs/00000000-0000-0000-0000-000000000004`, () =>
      jsonResponse(200, { ...archive[0], log: "plan output\n" }),
    );

    await cruise("log", "ACME-2291", "--archived", which);

    expect(output).toEqual(["plan output"]);
    expect(errors).toEqual(["#2 · PLAN · moved on · 2026-10-01 10:30 UTC · 20K chars"]);
  });

  it("refuses a number past the list", async () => {
    await expect(cruise("log", "ACME-2291", "--archived", "3")).rejects.toThrow("ACME-2291 has 2 archived logs; `cruise log ACME-2291 --list` numbers them.");
  });

  it("--phase of the current phase prints the current log", async () => {
    answer("GET", `/api/delivery/${id}/log`, current("implementing\n"));

    await cruise("log", "ACME-2291", "--phase", "implement");

    expect(output).toEqual(["implementing"]);
    expect(errors).toEqual(["IMPLEMENT · current"]);
  });

  it("--phase of an earlier phase prints its newest archived log", async () => {
    answer("GET", `/api/delivery/${id}/logs/00000000-0000-0000-0000-000000000004`, () =>
      jsonResponse(200, { ...archive[0], log: "plan output\n" }),
    );

    await cruise("log", "ACME-2291", "--phase", "PLAN");

    expect(output).toEqual(["plan output"]);
    expect(errors).toEqual(["#2 · PLAN · moved on · 2026-10-01 10:30 UTC · 20K chars"]);
  });

  it("--phase of the current phase falls back to the archive while its log is empty", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "PLAN", phaseStatus: "PENDING" }));
    answer("GET", `/api/delivery/${id}/log`, current(""));
    answer("GET", `/api/delivery/${id}/logs/00000000-0000-0000-0000-000000000004`, () =>
      jsonResponse(200, { ...archive[0], log: "the first plan\n" }),
    );

    await cruise("log", "ACME-2291", "--phase", "PLAN");

    expect(output).toEqual(["the first plan"]);
  });

  it("refuses a phase with no log, and one that does not exist", async () => {
    await expect(cruise("log", "ACME-2291", "--phase", "DESIGN")).rejects.toThrow("ACME-2291 has no log of DESIGN.");
    await expect(cruise("log", "ACME-2291", "--phase", "LUNCH")).rejects.toThrow(
      "Unknown phase LUNCH: one of RESEARCH, DESIGN, PLAN, IMPLEMENT, REVIEW, PREPARATION, TESTING, TEST_RESULT.",
    );
  });

  it("--bug prints the fix's log, and refuses a bug without a fix", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, () =>
      jsonResponse(200, [{ bugKey: "ACME-2300", status: "FAILED", logOutput: "fixing\nfailed\n", prs: [], feedback: [], reworkCount: 0 }]),
    );

    await cruise("log", "ACME-2291", "--bug", "acme-2300");
    await expect(cruise("log", "ACME-2291", "--bug", "ACME-2301")).rejects.toThrow("ACME-2301 has no fix on ACME-2291. See `cruise bugs ACME-2291`.");

    expect(output).toEqual(["fixing\nfailed"]);
  });

  it("refuses two selectors at once before asking the portal anything", async () => {
    await expect(cruise("log", "ACME-2291", "--list", "--phase", "PLAN")).rejects.toThrow("Use one of --list, --archived, --phase and --bug.");
    expect(requests).toEqual([]);
  });
});

describe("cruise status", () => {
  it("reads only the task, who is asking and the project's stages outside the QA phases and the queue", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));

    await cruise("status", "ACME-2291");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      "GET /api/auth/me",
      "GET /api/delivery/phase-groups",
    ]);
    expect(output[0]).toContain("ACME-2291  Add Shopify refund reason to summary sync");
  });

  it("links the card under the address of the project the task was read in", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", "/api/auth/me", () => jsonResponse(200, me));

    await cruise("status", "ACME-2291");

    expect(output[0]).toContain("Open      https://portal.test/p/qa-automation/delivery/ACME-2291");
  });

  it("links the old address, which the portal redirects, when the project cannot be read", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));

    await cruise("status", "ACME-2291");

    expect(output[0]).toContain("Open      https://portal.test/delivery/ACME-2291");
  });

  it("links the project's address when the portal remembers no last project", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", "/api/auth/me", () => jsonResponse(200, { ...me, lastProjectId: null }));

    await cruise("status", "ACME-2291");

    expect(output[0]).toContain("Open      https://portal.test/p/qa-automation/delivery/ACME-2291");
  });

  it("adds the QA environment in a QA phase and the place of a queued task", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "TESTING", phaseStatus: "WAITING_APPROVAL", queued: true }));
    answer("GET", `/api/delivery/${id}/qa/status`, () => jsonResponse(200, { configured: true, availableNumbers: [4], queuedCount: 0 }));
    answer("GET", `/api/delivery/${id}/queue-position`, () => jsonResponse(200, { position: 1 }));

    await cruise("status", "ACME-2291");

    expect(output[0]).toContain("queued yes, place 1");
    expect(output[0]).toContain("QA env    not deployed on a test server yet · free: #4");
  });

  it("says when the QA app cannot be read, and still shows the task", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "PREPARATION", phaseStatus: "WAITING_APPROVAL" }));
    answer("GET", `/api/delivery/${id}/qa/status`, () => jsonResponse(502, { message: "[Test server] request failed (timeout)" }));

    await cruise("status", "ACME-2291");

    expect(output[0]).toContain("QA env    unavailable: 502 [Test server] request failed (timeout)");
  });

  it("keeps escape sequences from the portal's text off the terminal", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ summary: "Refunds \u001b]0;pwned\u0007now" }));

    await cruise("status", "ACME-2291");

    expect(output[0]).toContain("ACME-2291  Refunds now");
  });

  it("prints the task alone under --json", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "TESTING", phaseStatus: "WAITING_APPROVAL", queued: true }));

    await cruise("--json", "status", "ACME-2291");

    expect(requests).toHaveLength(1);
    expect(JSON.parse(output.join("\n"))).toMatchObject({ phase: "TESTING" });
  });
});

/** Kate, who can open two projects; her request ran in QA-Automation, the one she opened last. */
const me = {
  id: "u1",
  email: "kate@acme.example",
  firstName: "Kate",
  lastName: "Example",
  roles: ["USER", "QA"],
  authProvider: "GOOGLE",
  projects: [
    { id: "p1", key: "backend", name: "Backend", roles: ["DEVELOPER"] },
    { id: "p2", key: "qa-automation", name: "QA-Automation", roles: ["QA"] },
  ],
  currentProjectId: "p2",
  lastProjectId: "p2",
};

describe("the project the commands work in", () => {
  const info = () => jsonResponse(200, { startedAt: null, version: "2.3.0", builtAt: null });

  it("is named on every call by --project", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, me));
    answer("GET", "/api/system/info", info);

    await cruise("--project", "qa-automation", "whoami");

    expect(requests.map((r) => r.headers["X-Cruise-Project"])).toEqual(["qa-automation", "qa-automation"]);
    expect(output).toEqual(["kate@acme.example (USER, QA)", "project qa-automation (QA-Automation)", "server https://portal.test · version 2.3.0"]);
  });

  it("is named by CRUISE_PROJECT when --project is not given, and --project wins over it", async () => {
    vi.stubEnv("CRUISE_PROJECT", "backend");
    answer("GET", "/api/auth/me", () => jsonResponse(200, me));
    answer("GET", "/api/system/info", info);

    await cruise("whoami");
    await cruise("--project", "qa-automation", "whoami");

    expect(requests.map((r) => r.headers["X-Cruise-Project"])).toEqual(["backend", "backend", "qa-automation", "qa-automation"]);
  });

  it("is said not to be the person's when --project or CRUISE_PROJECT names none of theirs, and whoami fails", async () => {
    // The portal answers /api/auth/me in a project of hers all the same; every other command would be refused.
    answer("GET", "/api/auth/me", () => jsonResponse(200, me));
    answer("GET", "/api/system/info", info);
    const refused = "Project backendx is not one of yours — other commands will be refused (the portal answered for qa-automation).";

    await expect(cruise("--project", "backendx", "whoami")).rejects.toMatchObject({ message: refused, exitCode: 1 });
    expect(output).toEqual(["kate@acme.example (USER, QA)", "server https://portal.test · version 2.3.0"]);

    output = [];
    await expect(cruise("--json", "--project", "backendx", "whoami")).rejects.toMatchObject({ message: refused, exitCode: 1 });
    expect(JSON.parse(output.join("\n"))).toMatchObject({ user: { currentProjectId: "p2" } });

    vi.stubEnv("CRUISE_PROJECT", "nowhere");
    await expect(cruise("whoami")).rejects.toThrow("Project nowhere is not one of yours");

    answer("GET", "/api/auth/me", () => jsonResponse(200, { ...me, projects: [], currentProjectId: null }));
    await expect(cruise("whoami")).rejects.toThrow("Project nowhere is not one of yours — other commands will be refused (you can open no project).");
  });

  it("takes a project named by its key or its id, in any case, for the person's", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, me));
    answer("GET", "/api/system/info", info);

    await cruise("--project", "QA-Automation", "whoami");
    await cruise("--project", "P1", "whoami");

    expect(output.filter((line) => line.startsWith("project "))).toHaveLength(2);
    expect(process.exitCode).toBeUndefined();
  });

  it("is left to the portal when nothing names one: whoami says which it picked", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, me));
    answer("GET", "/api/system/info", info);

    await cruise("whoami");

    expect(requests.map((r) => r.headers["X-Cruise-Project"])).toEqual([undefined, undefined]);
    expect(output[1]).toBe("project qa-automation (QA-Automation)");
  });

  it("is said to be none when the person can open no project, and not at all by a portal older than projects", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, { ...me, projects: [], currentProjectId: null }));
    answer("GET", "/api/system/info", info);
    await cruise("whoami");
    expect(output[1]).toBe("project none: you can open no project");

    output = [];
    const older = { id: me.id, email: me.email, firstName: me.firstName, lastName: me.lastName, roles: me.roles, authProvider: me.authProvider };
    answer("GET", "/api/auth/me", () => jsonResponse(200, older));
    await cruise("whoami");
    expect(output).toEqual(["kate@acme.example (USER, QA)", "server https://portal.test · version 2.3.0"]);
  });
});

/** Kate in two organizations: Acme, where she manages and reached QA-Automation last, and Globex. */
const twoOrgs = {
  ...me,
  organization: { id: "o1", name: "Acme Corp", slug: "acme" },
  organizations: [
    { id: "o1", slug: "acme", name: "Acme Corp", status: "ACTIVE", manager: true, projects: me.projects },
    { id: "o2", slug: "globex", name: "Globex", status: "SUSPENDED", manager: false, projects: [{ id: "p3", key: "backend", name: "Globex backend", roles: ["QA"] }] },
  ],
};

describe("the organization the commands work in", () => {
  const info = () => jsonResponse(200, { startedAt: null, version: "2.4.0", builtAt: null });

  it("is named by --org, by CRUISE_ORG, and by the org/ of --project, the last of which wins over CRUISE_ORG", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);

    await cruise("--org", "acme", "whoami");
    vi.stubEnv("CRUISE_ORG", "globex");
    await cruise("whoami");
    await cruise("--project", "ACME/backend", "whoami");

    const orgs = requests.filter((r) => r.path === "/api/auth/me");
    expect(orgs.map((r) => r.headers["X-Cruise-Org"])).toEqual(["acme", "globex", "ACME"]);
    expect(orgs.map((r) => r.headers["X-Cruise-Project"])).toEqual([undefined, undefined, "backend"]);
  });

  it("is refused when --org and the org of --project differ", async () => {
    await expect(cruise("--org", "globex", "--project", "acme/backend", "whoami")).rejects.toMatchObject({
      message: "--org and --project name different organizations",
      exitCode: 1,
    });
    expect(requests).toEqual([]);

    // The same organization, in another case, is no conflict.
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);
    await cruise("--org", "ACME", "--project", "acme/backend", "whoami");
  });

  it("is refused by whoami when the project key is in several of the person's organizations and none is named", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);

    await expect(cruise("--project", "backend", "whoami")).rejects.toMatchObject({
      message: "Project backend is in several of your organizations — name one with --org or {org}/backend",
      exitCode: 1,
    });

    // Naming one settles it, by --org or by org/key.
    await cruise("--org", "globex", "--project", "backend", "whoami");
    await cruise("--project", "acme/backend", "whoami");
  });

  it("takes --org over the org/ of CRUISE_PROJECT instead of calling them a conflict", async () => {
    vi.stubEnv("CRUISE_PROJECT", "acme/backend");
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);

    await cruise("--org", "globex", "whoami");

    expect(requests[0].headers["X-Cruise-Org"]).toBe("globex");
    expect(requests[0].headers["X-Cruise-Project"]).toBe("backend");
  });

  it("leaves an id on one side and a slug on the other for the portal to judge, not a conflict of the CLI's", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);

    await cruise("--org", "acme", "--project", "11111111-1111-1111-1111-111111111111/backend", "whoami").catch(() => undefined);
    await cruise("--org", "11111111-1111-1111-1111-111111111111", "--project", "acme/backend", "whoami").catch(() => undefined);

    expect(requests.filter((r) => r.path === "/api/auth/me")).toHaveLength(2);
    // Two different ids are a conflict all the same.
    await expect(
      cruise("--org", "11111111-1111-1111-1111-111111111111", "--project", "22222222-2222-2222-2222-222222222222/backend", "whoami"),
    ).rejects.toThrow("--org and --project name different organizations");
  });

  it("splits org/key at the last slash", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);

    await cruise("--project", "a/b/backend", "whoami").catch(() => undefined);

    expect(requests[0].headers["X-Cruise-Org"]).toBe("a/b");
    expect(requests[0].headers["X-Cruise-Project"]).toBe("backend");
  });

  it("is printed by whoami above the project", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);

    await cruise("whoami");

    expect(output).toEqual(["kate@acme.example (USER, QA)", "organization Acme Corp (acme)", "project qa-automation (QA-Automation)", "server https://portal.test · version 2.4.0"]);
  });

  it("is looked up by whoami among the organization's own projects: backend is Acme's and Globex's, qa-automation only Acme's", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));
    answer("GET", "/api/system/info", info);

    await cruise("--project", "globex/backend", "whoami");
    await expect(cruise("--project", "globex/qa-automation", "whoami")).rejects.toThrow(
      "Project globex/qa-automation is not one of yours — other commands will be refused (the portal answered for qa-automation).",
    );
    await expect(cruise("--org", "nowhere", "whoami")).rejects.toThrow("Organization nowhere is not one of yours");
  });

  it("is listed by cruise orgs, the current one marked", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));

    await cruise("orgs");

    expect(output.join("\n").split("\n")).toEqual([
      "   SLUG    NAME       ROLE     STATUS     PROJECTS",
      "*  acme    Acme Corp  Manager             2",
      "   globex  Globex              SUSPENDED  1",
    ]);
  });

  it("is listed by cruise orgs --json as the list the portal sent", async () => {
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));

    await cruise("--json", "orgs");

    expect(JSON.parse(output.join("\n"))).toEqual(twoOrgs.organizations);
  });

  it("is in the card link of status under /o/ when the portal sends organizations, and not otherwise", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", "/api/auth/me", () => jsonResponse(200, twoOrgs));

    await cruise("status", "ACME-2291");
    expect(output[0]).toContain("Open      https://portal.test/o/acme/p/qa-automation/delivery/ACME-2291");

    output = [];
    answer("GET", "/api/auth/me", () => jsonResponse(200, me));
    await cruise("status", "ACME-2291");
    expect(output[0]).toContain("Open      https://portal.test/p/qa-automation/delivery/ACME-2291");
  });
});

describe("cruise start-qa", () => {
  const ready = at({ phase: "PREPARATION", phaseStatus: "WAITING_APPROVAL", canActOnQa: true });
  const begun = at({
    phase: "PREPARATION",
    phaseStatus: "WAITING_APPROVAL",
    canActOnQa: true,
    phaseTimings: [{ phase: "PREPARATION", startedAt: "2026-10-10T09:00:00Z", completedAt: null }],
  });
  const free = (...availableNumbers: number[]) => () => jsonResponse(200, { configured: true, availableNumbers, queuedCount: 2 });
  const started = (message: string, warnings: string[] = []) => () => jsonResponse(200, { message, warnings });

  beforeEach(() => {
    answer("GET", "/api/delivery/by-key/ACME-2291", ready);
  });

  it("records a manual start and says what comes next, with the portal's warnings on stderr", async () => {
    answer(
      "POST",
      `/api/delivery/${id}/qa/start`,
      started("QA start recorded — deploy the task manually on the QA app", ["Automatic Jira transitions are switched off — move ACME-2291 to 'In Testing' yourself"]),
    );

    await cruise("start-qa", "acme-2291");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", `POST /api/delivery/${id}/qa/start`]);
    expect(requests[1].body).toEqual({ mode: "MANUAL" });
    expect(output).toEqual(["QA start recorded — deploy the task manually on the QA app", "When QA is done: `cruise approve ACME-2291`."]);
    expect(errors).toEqual(["Warning: Automatic Jira transitions are switched off — move ACME-2291 to 'In Testing' yourself"]);
  });

  it("keeps the portal's escape sequences out of its warnings on stderr", async () => {
    answer("POST", `/api/delivery/${id}/qa/start`, started("QA start recorded", ["Move ACME-2291 to \u001b[1mIn Testing\u001b[0m yourself\u0007"]));

    await cruise("start-qa", "ACME-2291");

    expect(errors).toEqual(["Warning: Move ACME-2291 to In Testing yourself"]);
  });

  it("--auto deploys on a server the QA app picks", async () => {
    answer("GET", `/api/delivery/${id}/qa/status`, free(2, 5));
    answer("POST", `/api/delivery/${id}/qa/start`, started("QA deploy requested on an auto-picked test server — app response: queued"));

    await cruise("start-qa", "ACME-2291", "--auto");

    expect(requests[2].body).toEqual({ mode: "AUTO" });
    expect(output[0]).toBe("QA deploy requested on an auto-picked test server — app response: queued");
  });

  it("--server deploys on a free server of its own choice, and implies --auto", async () => {
    answer("GET", `/api/delivery/${id}/qa/status`, free(2, 5));
    answer("POST", `/api/delivery/${id}/qa/start`, started("QA deploy requested on test server #5"));

    await cruise("start-qa", "ACME-2291", "--server", "5");

    expect(requests[2].body).toEqual({ mode: "AUTO", testServerNumber: 5 });
  });

  it("refuses a server that is not free, naming the free ones, before starting anything", async () => {
    answer("GET", `/api/delivery/${id}/qa/status`, free(2, 5));

    await expect(cruise("start-qa", "ACME-2291", "--server", "3")).rejects.toThrow("Test server #3 is not free. Free: #2, #5.");
    await expect(cruise("start-qa", "ACME-2291", "--server", "x")).rejects.toThrow("--server takes a test server's number, e.g. --server 3.");
    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
  });

  it("says the deploy waits when no server is free", async () => {
    answer("GET", `/api/delivery/${id}/qa/status`, free());
    answer("POST", `/api/delivery/${id}/qa/start`, started("QA deploy requested on an auto-picked test server"));

    await cruise("start-qa", "ACME-2291", "--auto");

    expect(errors).toEqual(["No test server is free; the QA app queues the deploy behind 2 waiting."]);
  });

  it("refuses --auto where the Test Server connection is not set up", async () => {
    answer("GET", `/api/delivery/${id}/qa/status`, () => jsonResponse(200, { configured: false }));

    await expect(cruise("start-qa", "ACME-2291", "--auto")).rejects.toThrow(
      "The Test Server connection is not set up on https://portal.test (Organization settings → Test Server); start QA without --auto and deploy by hand.",
    );
  });

  it("follows the card's rules: nothing to do once QA has started, no start for those without the QA role", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", begun);
    await cruise("start-qa", "ACME-2291");
    expect(output).toEqual(["QA started on ACME-2291 at 2026-10-10 09:00 UTC; there is nothing to start."]);
    expect(process.exitCode).toBeUndefined();

    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "PREPARATION", phaseStatus: "WAITING_APPROVAL" }));
    await expect(cruise("start-qa", "ACME-2291")).rejects.toThrow("Starting QA is for the QA role.");
    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
  });

  it("prints the task as it is afterwards under --json", async () => {
    answer("POST", `/api/delivery/${id}/qa/start`, started("QA start recorded — deploy the task manually on the QA app", ["Jira refused"]));
    answer("GET", `/api/delivery/${id}`, begun);

    await cruise("--json", "start-qa", "ACME-2291");

    expect(JSON.parse(output.join("\n"))).toMatchObject({ phaseTimings: [{ phase: "PREPARATION", startedAt: "2026-10-10T09:00:00Z" }] });
    expect(errors).toEqual(["Warning: Jira refused"]);
  });

  it("an answer that never came: QA that started counts as started", async () => {
    answer("POST", `/api/delivery/${id}/qa/start`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, begun);

    await cruise("start-qa", "ACME-2291");

    expect(output).toEqual(["The portal did not confirm Start QA, but QA has started on ACME-2291.", "When QA is done: `cruise approve ACME-2291`."]);
  });

  it("an answer that never came, and nothing shows QA started: it says so instead of starting again", async () => {
    answer("POST", `/api/delivery/${id}/qa/start`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, ready);

    await expect(cruise("start-qa", "ACME-2291")).rejects.toThrow(
      "The portal did not confirm Start QA on ACME-2291; nothing shows it started. Check with `cruise status ACME-2291` before starting it again.",
    );
  });
});

describe("cruise merge", () => {
  const original = { ...terminal };
  const typing = (...lines: string[]) => Object.assign(terminal, { interactive: () => true, input: Readable.from(lines), output: new PassThrough() });
  const core = (extra: Partial<RepoTargetInfo> = {}): RepoTargetInfo => ({
    repo: "core",
    branch: "feature/ACME-2291",
    branchCreated: true,
    prUrl: "https://github.com/acme-org/core/pull/8841",
    approvalCount: 1,
    humanApprovalCount: 1,
    prState: "OPEN",
    prConflicts: true,
    prUnresolvedThreads: 0,
    prCiState: "SUCCESS",
    ...extra,
  });
  const review = (extra: Partial<DeliveryTaskResponse> = {}) => task({ phase: "REVIEW", phaseStatus: "WAITING_APPROVAL", repoTargets: [core()], ...extra });
  const merged = (started: boolean, message: string, extra: Partial<DeliveryTaskResponse> = {}) => () =>
    jsonResponse(200, { started, message, task: review(extra) });
  const summary = [
    "Merge conflicts in core of ACME-2291:",
    "  An agent session merges production into feature/ACME-2291.",
    "  In every conflict production wins; the task's change is carried over on top only where it still fits. The session's log lists what it had to drop.",
    "  The merge commit is pushed to PR #8841. If the repository dismisses approvals on new commits, they have to be given again.",
  ];

  beforeEach(() => {
    answer("GET", "/api/delivery/by-key/ACME-2291", () => jsonResponse(200, review()));
    answer("GET", "/api/delivery/config", () => jsonResponse(200, { approvalThreshold: 2, jiraProjectKey: "ACME", jiraBrowseUrl: null, baseBranch: "production" }));
  });

  afterEach(() => {
    Object.assign(terminal, original);
  });

  it("says what the merge does, asks, and starts it on the repository with conflicts", async () => {
    typing("y\n");
    answer("POST", `/api/delivery/${id}/merge-conflicts`, merged(true, "Merge session started for core PR #8841", { phaseStatus: "RUNNING" }));

    await cruise("merge", "acme-2291", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      "GET /api/delivery/config",
      `POST /api/delivery/${id}/merge-conflicts`,
    ]);
    expect(requests[2].body).toEqual({ repo: "core" });
    expect(errors).toEqual(summary);
    expect(output).toEqual(["Merge session started for core PR #8841", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("does nothing unless the answer is yes", async () => {
    typing("\n");

    await expect(cruise("merge", "ACME-2291")).rejects.toThrow("Merge of core on ACME-2291 cancelled.");
    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
  });

  it("without a terminal, says what would happen and asks for --yes", async () => {
    Object.assign(terminal, { interactive: () => false });

    await expect(cruise("merge", "ACME-2291")).rejects.toThrow("The base branch wins every conflict of a merge; confirm it with --yes.");
    expect(errors).toEqual(summary);
    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
  });

  it("asks nothing with --yes, and says when GitHub reports the conflicts gone", async () => {
    answer("POST", `/api/delivery/${id}/merge-conflicts`, merged(false, "No conflicts in core PR #8841 any more — PR Info updated"));

    await cruise("merge", "ACME-2291", "--yes");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", `POST /api/delivery/${id}/merge-conflicts`]);
    expect(errors).toEqual([]);
    expect(output).toEqual(["No conflicts in core PR #8841 any more — PR Info updated"]);
  });

  it("follows the card's rules before asking anything: nothing to merge is no error", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", () => jsonResponse(200, review({ repoTargets: [core({ prConflicts: false })] })));

    await cruise("merge", "ACME-2291");

    expect(output).toEqual(["PR Info shows no merge conflicts on ACME-2291."]);
    expect(process.exitCode).toBeUndefined();
    expect(requests).toHaveLength(1);
  });

  it("watches the merge session, then says what PR Info shows", async () => {
    // The watch sleeps between polls and measures how long a status holds: both clocks move only as the test says.
    vi.useFakeTimers({ toFake: ["setTimeout", "Date"] });
    try {
      answer("POST", `/api/delivery/${id}/merge-conflicts`, merged(true, "Merge session started for core PR #8841", { phaseStatus: "RUNNING" }));
      answer(
        "GET",
        `/api/delivery/${id}`,
        () => jsonResponse(200, review({ phaseStatus: "RUNNING" })),
        () => jsonResponse(200, review({ repoTargets: [core({ prConflicts: false })] })),
      );

      let settled = false;
      const merging = cruise("merge", "ACME-2291", "--yes", "--no-log").finally(() => (settled = true));
      // The command reads its sign-in from disk before it polls: let that I/O through, then the watch's 5 s sleeps.
      for (let turn = 0; !settled && turn < 100; turn++) {
        await new Promise((resolve) => setImmediate(resolve));
        await vi.advanceTimersByTimeAsync(5_000);
      }
      await merging;

      expect(output.at(-1)).toBe("PR Info: no merge conflicts in core PR #8841 now.");
      expect(process.exitCode).toBe(0);
    } finally {
      vi.useRealTimers();
    }
  });

  it("an answer that never came: a task running now is merging", async () => {
    answer("POST", `/api/delivery/${id}/merge-conflicts`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, () => jsonResponse(200, review({ phaseStatus: "RUNNING" })));

    await cruise("merge", "ACME-2291", "--yes", "--no-watch");

    expect(output).toEqual(["The portal did not confirm the merge, but a session is running on ACME-2291.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("an answer that never came, and nothing runs: it says so instead of merging again", async () => {
    answer("POST", `/api/delivery/${id}/merge-conflicts`, gatewayTimeout);
    answer("GET", `/api/delivery/${id}`, () => jsonResponse(200, review()));

    await expect(cruise("merge", "ACME-2291", "--yes")).rejects.toThrow(
      "The portal did not confirm the merge of core on ACME-2291; nothing shows it started. Check with `cruise status ACME-2291` before trying again.",
    );
  });
});

describe("cruise run --queue", () => {
  const pending = (extra: Partial<DeliveryTaskResponse> = {}) => at({ phaseStatus: "PENDING", ...extra });

  it("puts a phase that has not run in the portal's queue and says its place", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", pending());
    answer("POST", `/api/delivery/${id}/enqueue`, () => jsonResponse(200, { message: "Task enqueued" }));
    answer("GET", `/api/delivery/${id}/queue-position`, () => jsonResponse(200, { position: 3 }));
    answer("GET", `/api/delivery/${id}`, pending({ queued: true }));

    await cruise("run", "ACME-2291", "--queue", "--no-watch");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual([
      "GET /api/delivery/by-key/ACME-2291",
      `POST /api/delivery/${id}/enqueue`,
      `GET /api/delivery/${id}/queue-position`,
      `GET /api/delivery/${id}`,
    ]);
    expect(output).toEqual([
      "Queued IMPLEMENT of ACME-2291, place 3; the portal starts it when a session slot is free.",
      "Watch it with `cruise watch ACME-2291`.",
    ]);
  });

  it("leaves a queued task where it is: queueing it again would put it last", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", pending({ queued: true }));
    answer("GET", `/api/delivery/${id}/queue-position`, () => jsonResponse(200, { position: 2 }));

    await cruise("run", "ACME-2291", "--queue", "--no-watch");

    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
    expect(output).toEqual(["IMPLEMENT of ACME-2291 is in the queue already, place 2.", "Watch it with `cruise watch ACME-2291`."]);
  });

  it("refuses a failed phase: the queue only starts phases that have not run", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phaseStatus: "FAILED" }));

    await expect(cruise("run", "ACME-2291", "--queue")).rejects.toThrow(
      "The queue starts phases that have not run, and IMPLEMENT of ACME-2291 failed. Continue it with `cruise run ACME-2291 --retry`, or start it over with `cruise run ACME-2291`.",
    );
    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
  });

  describe("an enqueue answered late", () => {
    beforeEach(() => {
      answer("GET", "/api/delivery/by-key/ACME-2291", pending());
      answer("POST", `/api/delivery/${id}/enqueue`, gatewayTimeout);
    });

    it("counts when the task is in the queue now", async () => {
      answer("GET", `/api/delivery/${id}`, pending({ queued: true }));
      answer("GET", `/api/delivery/${id}/queue-position`, () => jsonResponse(200, { position: 2 }));

      await cruise("run", "ACME-2291", "--queue", "--no-watch");

      expect(output).toEqual([
        "The portal did not confirm the queueing, but IMPLEMENT of ACME-2291 is in the queue now, place 2.",
        "Watch it with `cruise watch ACME-2291`.",
      ]);
    });

    it("counts when the portal has started the phase meanwhile", async () => {
      answer("GET", `/api/delivery/${id}`, at({ phaseStatus: "RUNNING" }));

      await cruise("run", "ACME-2291", "--queue", "--no-watch");

      expect(output[0]).toBe("The portal did not confirm the queueing, but IMPLEMENT of ACME-2291 has started already.");
    });

    it("says so when nothing shows it arrived, rather than queueing again", async () => {
      answer("GET", `/api/delivery/${id}`, pending());

      await expect(cruise("run", "ACME-2291", "--queue")).rejects.toThrow(
        "The portal did not confirm that it queued IMPLEMENT of ACME-2291; nothing shows it did. Check with `cruise status ACME-2291` before queueing it again.",
      );
      expect(requests.filter((r) => r.method === "POST")).toHaveLength(1);
    });
  });

  it("refuses --retry with --queue before asking the portal anything", async () => {
    await expect(cruise("run", "ACME-2291", "--queue", "--retry")).rejects.toThrow("Use --queue or --retry, not both: the queue starts a phase afresh.");
    expect(requests).toEqual([]);
  });

  it("points a start refused for want of a session slot at --queue", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", pending());
    answer("POST", `/api/delivery/${id}/start-phase`, () => jsonResponse(409, { message: "No free session slot: all 2 session slots of the server are in use." }));

    await expect(cruise("run", "ACME-2291", "--no-watch")).rejects.toThrow(
      "409 No free session slot: all 2 session slots of the server are in use. Queue it with `cruise run ACME-2291 --queue`: the portal starts it when a slot is free.",
    );
  });
});

describe("cruise bugs and cruise bugfix", () => {
  const original = { ...terminal };
  const typing = (...lines: string[]) => Object.assign(terminal, { interactive: () => true, input: Readable.from(lines), output: new PassThrough() });
  const fix = (status: string, extra: Record<string, unknown> = {}) => ({
    bugKey: "ACME-2300",
    status,
    logOutput: null,
    startedAt: null,
    mergedAt: null,
    updatedAt: null,
    reworkCount: 0,
    prs: [{ repo: "core", prUrl: "https://github.com/acme-org/core/pull/9001", merged: false, approvalCount: 0, humanApprovalCount: 0 }],
    feedback: [],
    fixReport: null,
    ...extra,
  });
  const fixes = (...list: Array<ReturnType<typeof fix>>) => () => jsonResponse(200, list);
  const hint = "See `cruise bugs ACME-2291` and `cruise log ACME-2291 --bug ACME-2300`.";

  beforeEach(() => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ phase: "TESTING", phaseStatus: "WAITING_APPROVAL" }));
  });

  afterEach(() => {
    Object.assign(terminal, original);
  });

  it("bugs lists the acceptance bugs and their fixes", async () => {
    answer("GET", `/api/delivery/${id}/bugs`, () =>
      jsonResponse(200, [{ key: "ACME-2300", summary: "Refund total \u001b[2Jis off", status: "In Testing", issueType: "Bug", assignee: null, description: null }]),
    );
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("FAILED")));

    await cruise("bugs", "ACME-2291");

    expect(output.join("\n").split("\n")).toEqual([
      "ACME-2300  Refund total is off",
      "           Bug · In Testing · nobody",
      "           fix FAILED",
      "           core  https://github.com/acme-org/core/pull/9001 · approvals 0 (0 human)",
    ]);
  });

  it("bugs prints both lists under --json", async () => {
    answer("GET", `/api/delivery/${id}/bugs`, () => jsonResponse(200, []));
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes());

    await cruise("--json", "bugs", "ACME-2291");

    expect(JSON.parse(output.join("\n"))).toEqual({ bugs: [], fixes: [] });
  });

  it("retry runs a failed fix again", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("FAILED")), fixes(fix("PENDING")));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/retry`, () => new Response(null, { status: 200 }));

    await cruise("bugfix", "retry", "ACME-2291", "acme-2300");

    expect(output).toEqual(["Retrying the fix of ACME-2300; it is PENDING now, and fixes run one at a time.", hint]);
  });

  it("refuses what the Bugs tab does not offer, before sending anything", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("MONITORING")));

    await expect(cruise("bugfix", "retry", "ACME-2291", "ACME-2300")).rejects.toThrow("Nothing to retry: the fix of ACME-2300 is MONITORING.");
    await expect(cruise("bugfix", "rework", "ACME-2291", "ACME-2399")).rejects.toThrow("ACME-2399 has no fix on ACME-2291.");
    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
  });

  it("rework starts a merged fix over, with the guidance when there is some", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("MERGED")), fixes(fix("PENDING", { reworkCount: 1 })));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/rework`, () => jsonResponse(200, { started: true }));

    await cruise("bugfix", "rework", "ACME-2291", "ACME-2300", "-m", "The cents are still off");

    expect(requests.find((r) => r.method === "POST")?.body).toEqual({ comment: "The cents are still off" });
    expect(output).toEqual(["Reworking the fix of ACME-2300 on a new branch (rework #1); it is PENDING now, and fixes run one at a time.", hint]);
  });

  it("changes starts a session on the pull request of a monitored fix", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("MONITORING")), fixes(fix("RUNNING")));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/request-changes`, () => jsonResponse(200, { started: true }));

    await cruise("bugfix", "changes", "ACME-2291", "ACME-2300", "-m", "Round half up");

    expect(requests.find((r) => r.method === "POST")?.body).toEqual({ comment: "Round half up" });
    expect(output).toEqual(["Requested changes on the fix of ACME-2300: a session works on its pull request.", hint]);
  });

  it("changes says when the session could not start", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("MONITORING")));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/request-changes`, () => jsonResponse(200, { started: false }));

    await expect(cruise("bugfix", "changes", "ACME-2291", "ACME-2300", "-m", "Round half up")).rejects.toThrow(
      "The portal saved your request on the fix of ACME-2300 but could not start a session on its pull request now (no free workspace or session slot); try again later.",
    );
  });

  it("full rework says what goes, asks for the bug key, and starts the fix over", async () => {
    typing("acme-2300\n");
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("MONITORING")), fixes(fix("PENDING", { reworkCount: 1 })));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/full-rework`, () => jsonResponse(200, { warnings: ["Could not delete branch fix/ACME-2300"] }));

    await cruise("bugfix", "full-rework", "ACME-2291", "ACME-2300");

    expect(errors).toEqual([
      "Full rework of the fix of ACME-2300 on ACME-2291 (now MONITORING):",
      "  core: pull request https://github.com/acme-org/core/pull/9001 closed, its branch deleted",
      "  Thrown away: the current attempt. A fresh one starts on a new branch, after the fixes queued before it.",
      "Warning: Could not delete branch fix/ACME-2300",
    ]);
    expect(output).toEqual(["Started the fix of ACME-2300 over (rework #1); it is PENDING now, and fixes run one at a time.", hint]);
  });

  it("full rework without a terminal asks for --yes, and -F - needs it too", async () => {
    Object.assign(terminal, { interactive: () => false });
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("MERGED")));

    await expect(cruise("bugfix", "full-rework", "ACME-2291", "ACME-2300")).rejects.toThrow(
      "Full rework of a fix closes its pull requests and deletes their branches; confirm it with --yes.",
    );
    await expect(cruise("bugfix", "full-rework", "ACME-2291", "ACME-2300", "-F", "-")).rejects.toThrow(
      "-F - reads the guidance from stdin, which leaves nothing to confirm with; add --yes.",
    );
    expect(requests.filter((r) => r.method === "POST")).toEqual([]);
  });

  it("an answer that never came: a fix that moved on counts as done, one that did not is said as such", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("FAILED")), fixes(fix("PENDING")));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/retry`, gatewayTimeout);

    await cruise("bugfix", "retry", "ACME-2291", "ACME-2300");
    expect(output).toEqual(["The portal did not confirm the retry, but the fix of ACME-2300 is PENDING now; fixes run one at a time.", hint]);

    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("MERGED")));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/full-rework`, gatewayTimeout);
    await expect(cruise("bugfix", "full-rework", "ACME-2291", "ACME-2300", "--yes")).rejects.toThrow(
      "The portal did not confirm the full rework of the fix of ACME-2300; nothing shows it arrived. Check with `cruise bugs ACME-2291` before sending it again.",
    );
  });

  it("prints the fix as it is afterwards under --json", async () => {
    answer("GET", `/api/delivery/${id}/bugfixes`, fixes(fix("FAILED")), fixes(fix("PENDING")));
    answer("POST", `/api/delivery/${id}/bugs/ACME-2300/retry`, () => new Response(null, { status: 200 }));

    await cruise("--json", "bugfix", "retry", "ACME-2291", "ACME-2300");

    expect(JSON.parse(output.join("\n"))).toMatchObject({ bugKey: "ACME-2300", status: "PENDING" });
  });
});

describe("cruise settings", () => {
  const modelsKey = "delivery.models-by-phase";
  const value = (v: string | null, from: "PROJECT" | "TASK" | "DEFAULT" = "PROJECT") => ({ value: v, from });
  const kept = JSON.stringify({ RESEARCH: { provider: "anthropic", model: "opus" }, REVIEW: { provider: "anthropic", model: "opus" } });
  const now = JSON.stringify({ RESEARCH: { provider: "anthropic", model: "opus" }, REVIEW: { provider: "openai", model: "gpt-5" } });
  const version = (n: number, extra: Record<string, unknown> = {}) => ({
    version: n,
    reason: "START",
    createdAt: `2026-11-${10 + n}T14:31:00Z`,
    createdBy: "olga.m@acme.example",
    changedKeys: [] as string[],
    sessions: 1,
    ...extra,
  });
  const settings = (overrides: Record<string, unknown> = {}) => ({
    snapshot: version(3, { reason: "EDIT", changedKeys: [modelsKey, "delivery.max-turns-per-phase"], sessions: 2, createdAt: "2026-11-20T14:31:00Z" }),
    entries: [{ key: modelsKey, group: "ENGINE", next: value(kept, "TASK"), snapshot: value(kept), backend: value(now), kept: true, setForTask: true }],
    prompts: [
      { key: "RESEARCH", next: { source: "PROJECT", version: 5 }, snapshot: { source: "PROJECT", version: 5 }, backend: { source: "PROJECT", version: 5 }, kept: true, setForTask: false },
      { key: "IMPLEMENT", next: { source: "PROJECT", version: 5 }, snapshot: { source: "PROJECT", version: 5 }, backend: { source: "PROJECT", version: 6 }, kept: true, setForTask: false },
      { key: "PROJECT_RULES", next: { source: "BUILTIN", hash: "aaa" }, snapshot: { source: "BUILTIN", hash: "aaa" }, backend: { source: "BUILTIN", hash: "bbb" }, kept: true, setForTask: false },
    ],
    phases: [
      { phase: "RESEARCH", state: "RAN", engine: "anthropic", model: "opus", runner: "LOCAL" },
      { phase: "REVIEW", state: "NEXT", engine: "anthropic", model: "opus", runner: "LOCAL" },
      { phase: "IMPLEMENT", state: "RAN", runner: "EXTERNAL", agent: "Forge" },
      { phase: "BugFix", state: "NEXT", engine: "anthropic", model: null, reportedModel: null, runner: "LOCAL" },
    ],
    versions: [version(1), version(2, { reason: "MID_TASK", sessions: 0 }), snapshotV3()],
    canUseProject: true,
    canEdit: true,
    projectDiffers: true,
    ...overrides,
  });
  const snapshotV3 = () => version(3, { reason: "EDIT", changedKeys: [modelsKey, "delivery.max-turns-per-phase"], sessions: 2, createdAt: "2026-11-20T14:31:00Z" });

  it("prints the snapshot, the phases, the prompts, the differences and the history, reading only the settings", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", `/api/delivery/${id}/settings`, () => jsonResponse(200, settings()));

    await cruise("settings", "acme-2291");

    expect(requests.map((r) => `${r.method} ${r.path}`)).toEqual(["GET /api/delivery/by-key/ACME-2291", `GET /api/delivery/${id}/settings`]);
    expect(output[0]).toBe(
      [
        "ACME-2291 · settings v3 · Changed for this task · Nov 20 14:31 · olga.m",
        "",
        "AI engine and model per phase",
        "  Research   Claude · opus     ran   (set for this task)",
        "  Review     Claude · opus     next  (set for this task)",
        "  Implement  Agent Forge       ran",
        "  Bug fix    Claude · default  next",
        "",
        "Prompt templates",
        "  Research prompt       Project v5",
        "  Implement prompt      Project v5  · project now: Project v6",
        "  Project rules prompt  Built-in",
        "",
        "Differences from the project",
        "  Review: Claude · opus → project now Codex · gpt-5  (set for this task)",
        "  Implement prompt: Project v5 → project now Project v6",
        "",
        "History",
        "  v3  Changed for this task: AI engine and model  ·  Nov 20 14:31  ·  olga.m  ·  2 sessions  (current)",
        "  v2  Taken mid-task  ·  Nov 12 14:31  ·  olga.m  ·  0 sessions",
        "  v1  Taken when Research started  ·  Nov 11 14:31  ·  olga.m  ·  1 session",
      ].join("\n"),
    );
  });

  it("says the task takes the project's settings when it has no snapshot, and that nothing differs", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", `/api/delivery/${id}/settings`, () =>
      jsonResponse(200, { snapshot: null, entries: [], prompts: [], phases: [], versions: [], canUseProject: false, canEdit: false, projectDiffers: false }),
    );

    await cruise("settings", "ACME-2291");

    expect(output[0]).toContain("ACME-2291 · Takes the project's settings when it starts");
    expect(output[0]).toContain("Differences from the project\n  None");
    expect(output[0]).not.toContain("History");
  });

  it("lists the last 5 versions, and all of them with --history", async () => {
    const versions = Array.from({ length: 7 }, (_, i) => version(i + 1));
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", `/api/delivery/${id}/settings`, () => jsonResponse(200, settings({ versions })));

    await cruise("settings", "ACME-2291");
    expect(output[0]).toContain("  v3  ");
    expect(output[0]).not.toContain("  v2  ");
    expect(output[0]).toContain("… 2 older versions; --history shows all");

    output.length = 0;
    await cruise("settings", "ACME-2291", "--history");
    expect(output[0]).toContain("  v1  ");
    expect(output[0]).not.toContain("older versions");
  });

  it("prints the portal's answer unchanged with --json", async () => {
    const body = settings();
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", `/api/delivery/${id}/settings`, () => jsonResponse(200, body));

    await cruise("--json", "settings", "ACME-2291");

    expect(JSON.parse(output[0])).toEqual(body);
  });

  it("strips terminal escapes from the portal's text", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({}));
    answer("GET", `/api/delivery/${id}/settings`, () => jsonResponse(200, settings({ phases: [{ phase: "REVIEW", state: "NEXT", runner: "EXTERNAL", agent: "\u001b[31mForge" }] })));

    await cruise("settings", "ACME-2291");

    expect(output[0]).toContain("Agent Forge");
    expect(output[0]).not.toContain("\u001b");
  });
});

describe("what reaches the terminal", () => {
  it("is the portal's text without escape sequences in cruise tasks, its columns measured on what is printed", async () => {
    const undated = { lastActivityAt: null, updatedAt: null };
    const items = [
      task({ ...undated, jiraStatus: "\u001b[1mIn Review\u001b[0m", summary: "Refunds \u001b]0;pwned\u0007now\r" }),
      task({ ...undated, issueKey: "ACME-2300", summary: "Plain" }),
    ];
    answer("GET", "/api/delivery/page?mine=false&size=50&page=0&sort=created&dir=desc", () =>
      jsonResponse(200, { items, totalElements: 2, totalPages: 1, page: 0 }),
    );

    await cruise("tasks", "--all");

    expect(output.join("\n").split("\n")).toEqual([
      "KEY        PHASE      STATUS   OWNER  JIRA         UPDATED  SUMMARY",
      "ACME-2291  IMPLEMENT  RUNNING  kate   In Review             Refunds now",
      "ACME-2300  IMPLEMENT  RUNNING  kate   In Progress           Plain",
    ]);
  });

  it("is the portal's text without escape sequences in whoami", async () => {
    const qa = { ...me.projects[1], name: "QA-\u001b]0;pwned\u0007Automation" };
    answer("GET", "/api/auth/me", () => jsonResponse(200, { ...me, email: "kate@acme.example\u001b[8m", projects: [me.projects[0], qa] }));
    answer("GET", "/api/system/info", () => jsonResponse(200, { startedAt: null, version: "2.3.0\u001b[2J\u0007", builtAt: null }));

    await cruise("whoami");

    expect(output).toEqual(["kate@acme.example (USER, QA)", "project qa-automation (QA-Automation)", "server https://portal.test · version 2.3.0"]);
  });

  it("escapes DEL and the C1 control characters under --json, which JSON leaves raw, and keeps the answer whole", async () => {
    answer("GET", "/api/delivery/by-key/ACME-2291", at({ summary: "Refunds \u009b2Jnow\u007f" }));

    await cruise("--json", "status", "ACME-2291");

    const printed = output.join("\n");
    expect(printed).toContain('"summary": "Refunds \\u009b2Jnow\\u007f"');
    expect(JSON.parse(printed)).toMatchObject({ summary: "Refunds \u009b2Jnow\u007f" });
  });
});
