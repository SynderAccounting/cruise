import { afterEach, describe, expect, it, vi } from "vitest";
import {
  SLOW_REQUEST_MS,
  advance,
  archivedLog,
  fullReworkBugFix,
  mergeConflicts,
  queuePosition,
  requestBugFixChanges,
  reworkBugFix,
  startQa,
  continuePhase,
  createTask,
  createCruiseTask,
  findTask,
  fullRework,
  getLog,
  getLogSince,
  getTask,
  normalizeKey,
  qaRework,
  requestChanges,
  requireTask,
  setRepos,
  startPhase,
  stopPhase,
} from "../src/api/delivery.js";
import { ApiClient } from "../src/api/http.js";
import { MemoryStore, jsonResponse, task } from "./fixtures.js";

const server = "https://portal.test";

function api(fetchImpl: ReturnType<typeof vi.fn>) {
  return new ApiClient({ server, store: new MemoryStore(), envToken: "token", fetchImpl: fetchImpl as unknown as typeof fetch, log: () => {} });
}

function call(fetchImpl: ReturnType<typeof vi.fn>, index = 0): { url: string; init: RequestInit } {
  const [url, init] = fetchImpl.mock.calls[index];
  return { url: String(url), init: init as RequestInit };
}

describe("normalizeKey", () => {
  it("trims and upper-cases", () => {
    expect(normalizeKey("  acme-2291 ")).toBe("ACME-2291");
  });
});

describe("findTask and requireTask", () => {
  it("returns the task for a key and encodes the key in the path", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, task()));
    await expect(findTask(api(fetchImpl), "ACME/1")).resolves.toMatchObject({ issueKey: "ACME-2291" });
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/by-key/ACME%2F1");
  });

  it("returns null when the portal has no task for the key", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(404, { message: "Delivery task not found: ACME-1", errors: null }));
    await expect(findTask(api(fetchImpl), "ACME-1")).resolves.toBeNull();
  });

  it("requireTask names the key and the server when there is none", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(404, { message: "nope", errors: null }));
    await expect(requireTask(api(fetchImpl), "ACME-1")).rejects.toThrow("No task for ACME-1 on https://portal.test.");
  });

  it("passes other errors through", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(500, { message: "boom", errors: null }));
    await expect(findTask(api(fetchImpl), "ACME-1")).rejects.toThrow("500 boom");
  });
});

describe("actions", () => {
  it("createCruiseTask posts the task's title, text and repositories, nothing started unless asked", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(201, task({ issueKey: "WEB-1" })));
    await createCruiseTask(api(fetchImpl), { title: "Round totals", description: "Half-up.", repos: ["web-app"] });
    const { url, init } = call(fetchImpl);
    expect(url).toBe("https://portal.test/api/delivery/tasks");
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual({ devTested: false, start: false, title: "Round totals", description: "Half-up.", repos: ["web-app"] });
  });

  it("createTask posts the key", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(201, task()));
    await createTask(api(fetchImpl), "ACME-2291");
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/create");
    expect(call(fetchImpl).init.method).toBe("POST");
    expect(JSON.parse(call(fetchImpl).init.body as string)).toEqual({ issueKey: "ACME-2291" });
  });

  it("setRepos puts the list", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, task()));
    await setRepos(api(fetchImpl), "task-1", ["core", "web"]);
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/repos");
    expect(call(fetchImpl).init.method).toBe("PUT");
    expect(JSON.parse(call(fetchImpl).init.body as string)).toEqual({ repos: ["core", "web"] });
  });

  it("advance sends autoStart as a query parameter", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, task()));
    await advance(api(fetchImpl), "task-1", true);
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/advance?autoStart=true");
    expect(call(fetchImpl).init.method).toBe("POST");
  });

  it("stopPhase posts to stop-phase and answers the task", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, task({ phaseStatus: "FAILED" })));
    await expect(stopPhase(api(fetchImpl), "task-1")).resolves.toMatchObject({ phaseStatus: "FAILED" });
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/stop-phase");
    expect(call(fetchImpl).init.method).toBe("POST");
  });

  it("requestChanges posts the comment, and the repositories only when given", async () => {
    const fetchImpl = vi.fn().mockImplementation(async () => jsonResponse(200, task()));
    await requestChanges(api(fetchImpl), "task-1", "Handle the empty list");
    await requestChanges(api(fetchImpl), "task-1", "Handle the empty list", ["core"]);
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/request-changes");
    expect(JSON.parse(call(fetchImpl, 0).init.body as string)).toEqual({ comment: "Handle the empty list" });
    expect(JSON.parse(call(fetchImpl, 1).init.body as string)).toEqual({ comment: "Handle the empty list", repos: ["core"] });
  });

  it("qaRework posts what it was given and answers whether a session started", async () => {
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(200, { started: true }))
      .mockResolvedValueOnce(jsonResponse(200, { started: false }));
    await expect(qaRework(api(fetchImpl), "task-1")).resolves.toBe(true);
    await expect(qaRework(api(fetchImpl), "task-1", "Fix the date format", ["core"])).resolves.toBe(false);
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/qa-rework");
    expect(JSON.parse(call(fetchImpl, 0).init.body as string)).toEqual({});
    expect(JSON.parse(call(fetchImpl, 1).init.body as string)).toEqual({ comment: "Fix the date format", repos: ["core"] });
  });

  it("fullRework posts the phase and answers the warnings", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { warnings: ["Could not delete branch x"] }));
    await expect(fullRework(api(fetchImpl), "task-1", { fromPhase: "PLAN", comment: "Use the queue" })).resolves.toEqual([
      "Could not delete branch x",
    ]);
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/full-rework");
    expect(JSON.parse(call(fetchImpl).init.body as string)).toEqual({ fromPhase: "PLAN", comment: "Use the queue" });
  });
});

describe("timeouts", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("create, start, continue and advance wait 150 s", async () => {
    const request = vi.spyOn(ApiClient.prototype, "request");
    const client = api(vi.fn().mockImplementation(async () => jsonResponse(200, task())));

    await createTask(client, "ACME-2291");
    await startPhase(client, "task-1");
    await continuePhase(client, "task-1");
    await advance(client, "task-1", true);

    expect(SLOW_REQUEST_MS).toBe(150_000);
    expect(request.mock.calls.map(([method, path, opts]) => [method, path, opts?.timeoutMs])).toEqual([
      ["POST", "/api/delivery/create", 150_000],
      ["POST", "/api/delivery/task-1/start-phase", 150_000],
      ["POST", "/api/delivery/task-1/continue", 150_000],
      ["POST", "/api/delivery/task-1/advance", 150_000],
    ]);
  });

  it("request changes, the QA rework and a full rework wait 150 s: each may start or tear down work before answering", async () => {
    const request = vi.spyOn(ApiClient.prototype, "request");
    const client = api(vi.fn().mockImplementation(async () => jsonResponse(200, {})));

    await requestChanges(client, "task-1", "Handle the empty list");
    await qaRework(client, "task-1");
    await fullRework(client, "task-1", { fromPhase: "IMPLEMENT" });

    expect(request.mock.calls.map(([method, path, opts]) => [method, path, opts?.timeoutMs])).toEqual([
      ["POST", "/api/delivery/task-1/request-changes", 150_000],
      ["POST", "/api/delivery/task-1/qa-rework", 150_000],
      ["POST", "/api/delivery/task-1/full-rework", 150_000],
    ]);
  });

  it("reads keep the usual timeout", async () => {
    const request = vi.spyOn(ApiClient.prototype, "request");
    const client = api(vi.fn().mockImplementation(async () => jsonResponse(200, task())));

    await findTask(client, "ACME-2291");
    await getTask(client, "task-1");

    expect(request.mock.calls.map(([, , opts]) => opts?.timeoutMs)).toEqual([undefined, undefined]);
  });
});

describe("getLog", () => {
  it("returns the whole log text", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { log: "a\nb\n", from: 0, length: 4, epoch: 0 }));
    await expect(getLog(api(fetchImpl), "task-1")).resolves.toBe("a\nb\n");
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/log");
  });
});

describe("getLogSince", () => {
  it("asks for the whole log until it has an offset, and hands back where the text starts", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { log: "a\nb\n", from: 0, length: 4, epoch: 2 }));
    await expect(getLogSince(api(fetchImpl), "task-1", 0, undefined)).resolves.toEqual({ log: "a\nb\n", from: 0, length: 4, epoch: 2 });
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/log");
  });

  it("asks for what came after the offset of the epoch it was given", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { log: "c\n", from: 4, length: 6, epoch: 2 }));
    await expect(getLogSince(api(fetchImpl), "task-1", 4, 2)).resolves.toEqual({ log: "c\n", from: 4, length: 6, epoch: 2 });
    expect(call(fetchImpl).url).toBe("https://portal.test/api/delivery/task-1/log?after=4&epoch=2");
  });

  it("reads an empty or missing log as an empty string", async () => {
    await expect(getLogSince(api(vi.fn().mockResolvedValue(jsonResponse(200, { log: "" }))), "t", 0, undefined)).resolves.toMatchObject({ log: "" });
    await expect(getLogSince(api(vi.fn().mockResolvedValue(jsonResponse(200, { log: null }))), "t", 0, undefined)).resolves.toMatchObject({ log: "" });
    await expect(getLogSince(api(vi.fn().mockResolvedValue(new Response(null, { status: 204 }))), "t", 0, undefined)).resolves.toMatchObject({ log: "" });
  });
});

describe("the card-only actions", () => {
  const id = "11111111-1111-1111-1111-111111111111";
  const body = (fetchImpl: ReturnType<typeof vi.fn>) => JSON.parse(String(call(fetchImpl).init.body));

  it("startQa sends the mode, and the test server's number only when one is chosen", async () => {
    const fetchImpl = vi.fn().mockImplementation(async () => jsonResponse(200, { message: "QA start recorded", warnings: [] }));
    await startQa(api(fetchImpl), id, "MANUAL");
    await startQa(api(fetchImpl), id, "AUTO", 3);
    expect(call(fetchImpl, 0).url).toBe(`${server}/api/delivery/${id}/qa/start`);
    expect(JSON.parse(String(call(fetchImpl, 0).init.body))).toEqual({ mode: "MANUAL" });
    expect(JSON.parse(String(call(fetchImpl, 1).init.body))).toEqual({ mode: "AUTO", testServerNumber: 3 });
  });

  it("mergeConflicts names the repository in the body", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { started: true, message: "Merge session started for core PR #1", task: task() }));
    await expect(mergeConflicts(api(fetchImpl), id, "core")).resolves.toMatchObject({ started: true });
    expect(body(fetchImpl)).toEqual({ repo: "core" });
  });

  it("queuePosition is null for a task that is not queued", async () => {
    const fetchImpl = vi.fn().mockResolvedValueOnce(jsonResponse(200, { position: null })).mockResolvedValueOnce(jsonResponse(200, { position: 2 }));
    await expect(queuePosition(api(fetchImpl), id)).resolves.toBeNull();
    await expect(queuePosition(api(fetchImpl), id)).resolves.toBe(2);
  });

  it("the bug-fix calls encode the bug key and send a comment only when there is one", async () => {
    const fetchImpl = vi.fn().mockImplementation(async () => jsonResponse(200, { started: true, warnings: ["kept a branch"] }));
    await expect(reworkBugFix(api(fetchImpl), id, "ACME 1")).resolves.toBe(true);
    await reworkBugFix(api(fetchImpl), id, "ACME-1", "Still broken");
    await expect(requestBugFixChanges(api(fetchImpl), id, "ACME-1", "Check the total")).resolves.toBe(true);
    await expect(fullReworkBugFix(api(fetchImpl), id, "ACME-1")).resolves.toEqual(["kept a branch"]);
    expect(call(fetchImpl, 0).url).toBe(`${server}/api/delivery/${id}/bugs/ACME%201/rework`);
    expect(JSON.parse(String(call(fetchImpl, 0).init.body))).toEqual({});
    expect(JSON.parse(String(call(fetchImpl, 1).init.body))).toEqual({ comment: "Still broken" });
    expect(call(fetchImpl, 2).url).toBe(`${server}/api/delivery/${id}/bugs/ACME-1/request-changes`);
    expect(JSON.parse(String(call(fetchImpl, 2).init.body))).toEqual({ comment: "Check the total" });
    expect(JSON.parse(String(call(fetchImpl, 3).init.body))).toEqual({});
  });

  it("archivedLog reads one log by its id", async () => {
    const fetchImpl = vi.fn().mockResolvedValue(jsonResponse(200, { id: "a/b", log: "text" }));
    await expect(archivedLog(api(fetchImpl), id, "a/b")).resolves.toMatchObject({ log: "text" });
    expect(call(fetchImpl).url).toBe(`${server}/api/delivery/${id}/logs/a%2Fb`);
  });
});
