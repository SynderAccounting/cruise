import { describe, expect, it, vi } from "vitest";
import type { LogRead } from "../src/api/delivery.js";
import { LogTail } from "../src/watch/logTail.js";

/** A portal that answers the reads in order and records what each one asked for. */
function portal(...answers: LogRead[]) {
  const read = vi.fn<(after: number, epoch: number | undefined) => Promise<LogRead>>();
  answers.forEach((answer) => read.mockResolvedValueOnce(answer));
  return read;
}

describe("LogTail", () => {
  it("reads the whole log once, then only what came since, and hands back all of it", async () => {
    const read = portal({ log: "a\n", from: 0, length: 2, epoch: 1 }, { log: "b\n", from: 2, length: 4, epoch: 1 });
    const tail = new LogTail(read);

    await expect(tail.next()).resolves.toBe("a\n");
    await expect(tail.next()).resolves.toBe("a\nb\n");
    expect(read.mock.calls).toEqual([
      [0, undefined],
      [2, 1],
    ]);
  });

  it("starts over from what the portal sends when the log was replaced", async () => {
    const read = portal({ log: "old run\n", from: 0, length: 8, epoch: 1 }, { log: "--- FULL REWORK ---\n", from: 0, length: 20, epoch: 2 });
    const tail = new LogTail(read);

    await tail.next();
    await expect(tail.next()).resolves.toBe("--- FULL REWORK ---\n");
  });
});
