import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Readable } from "node:stream";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { readFeedback } from "../src/commands/feedback.js";

let dir: string;

beforeEach(async () => {
  dir = await mkdtemp(join(tmpdir(), "cruise-feedback-"));
});

afterEach(async () => {
  await rm(dir, { recursive: true, force: true });
});

describe("readFeedback", () => {
  it("takes -m, trimmed", async () => {
    await expect(readFeedback({ message: "  Handle the empty list \n" })).resolves.toBe("Handle the empty list");
  });

  it("reads -F from a file", async () => {
    const path = join(dir, "feedback.md");
    await writeFile(path, "Line one\nLine two\n");
    await expect(readFeedback({ file: path })).resolves.toBe("Line one\nLine two");
  });

  it("reads -F - from stdin, whole, a character split between two chunks included", async () => {
    const euro = Buffer.from("€");
    const chunks = [Buffer.from("Use "), euro.subarray(0, 1), euro.subarray(1), Buffer.from(" rates\n")];
    await expect(readFeedback({ file: "-" }, Readable.from(chunks))).resolves.toBe("Use € rates");
  });

  it("is undefined without text, or with only whitespace", async () => {
    await expect(readFeedback({})).resolves.toBeUndefined();
    await expect(readFeedback({ message: "   " })).resolves.toBeUndefined();
  });

  it("refuses -m and -F together", async () => {
    await expect(readFeedback({ message: "a", file: "b" })).rejects.toThrow("Use -m or -F, not both.");
  });

  it("names a file it cannot read", async () => {
    const path = join(dir, "missing.md");
    await expect(readFeedback({ file: path })).rejects.toThrow(`Cannot read ${path}: ENOENT.`);
  });
});
