import { describe, expect, it } from "vitest";
import { renderTasks, tasksQuery } from "../src/commands/tasks.js";
import { PHASE_ORDER } from "../src/render/task.js";
import { task } from "./fixtures.js";

const now = Date.parse("2026-10-02T12:00:00Z");
const base = { size: "50", page: "1", sort: "created", dir: "desc" };

describe("tasksQuery", () => {
  it("maps flags to the page endpoint's parameters, upper-casing enum values", () => {
    expect(tasksQuery({ ...base, all: false, status: ["running", "waiting_approval"], phase: ["implement"], size: "20", page: "2" })).toEqual({
      mine: true,
      size: 20,
      page: 1,
      sort: "created",
      dir: "desc",
      phase: ["IMPLEMENT"],
      pipelineStatus: ["RUNNING", "WAITING_APPROVAL"],
      group: undefined,
      q: undefined,
    });
    expect(tasksQuery({ ...base, all: true, group: ["qa"], q: "refund" })).toMatchObject({ mine: false, group: ["QA"], q: "refund" });
  });

  it("rejects bad numbers and unknown sort or direction", () => {
    expect(() => tasksQuery({ ...base, size: "0" })).toThrow("--size must be a whole number between 1 and 200");
    expect(() => tasksQuery({ ...base, size: "201" })).toThrow("--size must be a whole number between 1 and 200");
    expect(() => tasksQuery({ ...base, page: "0" })).toThrow("--page must be 1 or more");
    expect(() => tasksQuery({ ...base, sort: "age" })).toThrow("--sort must be created, assignee, phase or status");
    expect(() => tasksQuery({ ...base, dir: "up" })).toThrow("--dir must be asc or desc");
  });

  it("rejects an unknown status, phase or group", () => {
    expect(() => tasksQuery({ ...base, status: ["bogus"] })).toThrow(
      "--status must be one of PENDING, RUNNING, WAITING_APPROVAL, COMPLETED, FAILED",
    );
    expect(() => tasksQuery({ ...base, phase: ["bogus"] })).toThrow(`--phase must be one of ${PHASE_ORDER.join(", ")}`);
    expect(() => tasksQuery({ ...base, group: ["bogus"] })).toThrow("--group must be one of ANALYSIS, DEVELOPMENT, QA");
  });

  it("accepts valid status, phase and group values regardless of case", () => {
    expect(() => tasksQuery({ ...base, status: ["pending", "failed"], phase: ["done"], group: ["development"] })).not.toThrow();
  });

  it("includes mineName when mine is true and a name is given", () => {
    expect(tasksQuery({ ...base }, "Kate Example")).toMatchObject({ mine: true, mineName: "Kate Example" });
  });

  it("omits mineName when --all is set, even with a name given", () => {
    expect(tasksQuery({ ...base, all: true }, "Kate Example")).not.toHaveProperty("mineName");
  });
});

describe("renderTasks", () => {
  it("prints one row per task with the owner's local part and a relative time", () => {
    const text = renderTasks({ items: [task()], totalElements: 1, totalPages: 1, page: 0 }, { mine: true, size: 50, now });

    expect(text.split("\n")).toEqual([
      "KEY        PHASE      STATUS   OWNER  JIRA         UPDATED  SUMMARY",
      "ACME-2291  IMPLEMENT  RUNNING  kate   In Progress  27m      Add Shopify refund reason to summary sync",
    ]);
  });

  it("adds a footer when there are more pages", () => {
    const items = [task({ issueKey: "ACME-1" }), task({ issueKey: "ACME-2" })];
    const text = renderTasks({ items, totalElements: 5, totalPages: 3, page: 1 }, { mine: false, size: 2, now });

    expect(text.split("\n").at(-1)).toBe("Showing 3-4 of 5 (page 2 of 3). Use --page 3 for more.");
  });

  it("explains an empty list and the mine filter", () => {
    const empty = { items: [], totalElements: 0, totalPages: 0, page: 0 };
    expect(renderTasks(empty, { mine: true, size: 50, now })).toBe("No tasks match.\nOnly your tasks are listed; add --all to see everyone's.");
    expect(renderTasks(empty, { mine: false, size: 50, now })).toBe("No tasks match.");
  });

  it("explains a page past the end", () => {
    const pastEnd = { items: [], totalElements: 5, totalPages: 1, page: 3 };
    expect(renderTasks(pastEnd, { mine: true, size: 50, now })).toBe("Page 4 is past the end: 5 tasks on 1 page(s).");
  });
});
