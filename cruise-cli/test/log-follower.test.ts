import { describe, expect, it } from "vitest";
import { LogFollower } from "../src/watch/logFollower.js";

const numbered = (count: number) => Array.from({ length: count }, (_, i) => `line ${i}`);
const text = (lines: string[]) => `${lines.join("\n")}\n`;

describe("LogFollower", () => {
  it("shows the last lines when attaching and notes the rest", () => {
    expect(new LogFollower(2).start("a\nb\nc\n")).toEqual(["… 1 earlier line not shown", "b", "c"]);
    expect(new LogFollower(5).start("a\nb\n")).toEqual(["a", "b"]);
    expect(new LogFollower(0).start("a\nb\n")).toEqual([]);
  });

  it("shows at most 200 lines when attaching, whatever was asked for", () => {
    const lines = new LogFollower(500).start(text(numbered(300)));
    expect(lines[0]).toBe("… 100 earlier lines not shown");
    expect(lines).toHaveLength(201);
    expect(lines[200]).toBe("line 299");
  });

  it("prints only what was appended, and only complete lines", () => {
    const follower = new LogFollower(20);
    expect(follower.start("a\nb")).toEqual(["a"]);
    expect(follower.next("a\nb")).toEqual({ lines: [], restarted: false });
    expect(follower.next("a\nbc\nd\n")).toEqual({ lines: ["bc", "d"], restarted: false });
    expect(follower.next("a\nbc\nd\ne\n")).toEqual({ lines: ["e"], restarted: false });
  });

  it("caps a long continuation at 200 lines, noting the rest", () => {
    const follower = new LogFollower(20);
    follower.start("a\n");
    const { lines, restarted } = follower.next(`a\n${text(numbered(300))}`);
    expect(restarted).toBe(false);
    expect(lines[0]).toBe("… 100 earlier lines not shown");
    expect(lines).toHaveLength(201);
    expect(lines[200]).toBe("line 299");
  });

  it("follows a log whose end the portal rewrote, printing only the new tail and no marker", () => {
    const follower = new LogFollower(20);
    follower.start("a\nb\nc\n");
    expect(follower.next("a\nb\nd\n")).toEqual({ lines: ["d"], restarted: false });
    expect(follower.next("a\nb\nd\ne\n")).toEqual({ lines: ["e"], restarted: false });
  });

  it("prints a rewritten line again from its start", () => {
    const follower = new LogFollower(20);
    follower.start("first line\nsecond line\n");
    expect(follower.next("first line\nsecond lane\n")).toEqual({ lines: ["second lane"], restarted: false });
  });

  it("stays silent about a log that lost its end until it grows again", () => {
    const follower = new LogFollower(20);
    follower.start("a\nb\nc\n");
    expect(follower.next("a\nb\n")).toEqual({ lines: [], restarted: false });
    expect(follower.next("a\nb\nd\n")).toEqual({ lines: ["d"], restarted: false });
  });

  it("drops a partial line that a rewrite replaced", () => {
    const follower = new LogFollower(20);
    follower.start("a\nb\nhalf");
    expect(follower.next("a\nb\nwhole\n")).toEqual({ lines: ["whole"], restarted: false });
  });

  it("reports a replaced log as restarted", () => {
    const follower = new LogFollower(20);
    follower.start("old 1\nold 2\n");
    expect(follower.next("new 1\n")).toEqual({ lines: ["--- log restarted ---", "new 1"], restarted: true });
    expect(follower.next("new 1\nnew 2\n")).toEqual({ lines: ["new 2"], restarted: false });
  });

  it("takes a log that keeps less than half of the old one as replaced", () => {
    const follower = new LogFollower(20);
    follower.start("same start, old text\nold line 2\nold line 3\n");
    expect(follower.next("same start, new text\n")).toEqual({ lines: ["--- log restarted ---", "same start, new text"], restarted: true });
  });

  it("prints the old partial line before the restart marker", () => {
    const follower = new LogFollower(20);
    follower.start("old\npartial");
    expect(follower.next("new\n")).toEqual({ lines: ["partial", "--- log restarted ---", "new"], restarted: true });
  });

  it("caps a restarted log at 200 lines", () => {
    const follower = new LogFollower(20);
    follower.start("old\n");
    const { lines } = follower.next(text(numbered(250)));
    expect(lines[0]).toBe("--- log restarted ---");
    expect(lines[1]).toBe("… 50 earlier lines not shown");
    expect(lines).toHaveLength(202);
  });

  it("stays silent about a wiped log and follows its new text", () => {
    const follower = new LogFollower(20);
    follower.start("old\n");
    expect(follower.next("")).toEqual({ lines: [], restarted: false });
    expect(follower.next("new\n")).toEqual({ lines: ["new"], restarted: false });
  });

  it("prints the old partial line when the log is wiped", () => {
    const follower = new LogFollower(20);
    follower.start("a\npartial");
    expect(follower.next("")).toEqual({ lines: ["partial"], restarted: false });
    expect(follower.next("new\n")).toEqual({ lines: ["new"], restarted: false });
  });

  it("flushes a partial last line when watching stops", () => {
    const follower = new LogFollower(20);
    follower.start("a\npartial");
    expect(follower.flush()).toEqual(["partial"]);
    expect(follower.flush()).toEqual([]);
  });

  it("prints no empty line for the newline that ends a flushed line", () => {
    const follower = new LogFollower(20);
    follower.start("work\n--- Claude session ended (exit code: 0) ---");
    expect(follower.flush()).toEqual(["--- Claude session ended (exit code: 0) ---"]);
    expect(follower.next("work\n--- Claude session ended (exit code: 0) ---")).toEqual({ lines: [], restarted: false });
    expect(follower.next("work\n--- Claude session ended (exit code: 0) ---\n=== SESSION START: web (IMPLEMENT) ===\n")).toEqual({
      lines: ["=== SESSION START: web (IMPLEMENT) ==="],
      restarted: false,
    });
  });
});
