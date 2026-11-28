import { describe, expect, it } from "vitest";
import { oneLine, sanitize } from "../src/watch/sanitize.js";

describe("sanitize", () => {
  it("removes colour codes and cursor moves", () => {
    expect(sanitize("\u001b[1;31mfailed\u001b[0m in 3 s")).toBe("failed in 3 s");
    expect(sanitize("\u001b[2K\u001b[1Gprogress")).toBe("progress");
    expect(sanitize("\u001b[38:5:196mred\u001b[m")).toBe("red");
  });

  it("removes a window title and a hyperlink's wrapping, keeping its text", () => {
    expect(sanitize("\u001b]0;agent@box: ~/repo\u0007compiling")).toBe("compiling");
    expect(sanitize("see \u001b]8;;https://example.com\u001b\\the docs\u001b]8;;\u001b\\ now")).toBe("see the docs now");
  });

  it("removes short escape sequences and a lone escape", () => {
    expect(sanitize("\u001b(B\u001b[mplain\u001b7\u001b8")).toBe("plain");
    expect(sanitize("cut off\u001b")).toBe("cut off");
  });

  it("removes carriage returns and other control characters, keeping tabs", () => {
    expect(sanitize("line\r")).toBe("line");
    expect(sanitize("10%\r100%")).toBe("10%100%");
    expect(sanitize("a\tb")).toBe("a\tb");
    expect(sanitize("bell\u0007 nul\u0000 del\u007f c1\u009b")).toBe("bell nul del c1");
  });

  it("leaves ordinary text alone", () => {
    const text = "IMPLEMENT · RUNNING · repo 1 of 2 → Edit(src/main/kotlin/…/Mapper.kt) — «ok» 日本";
    expect(sanitize(text)).toBe(text);
  });
});

describe("oneLine", () => {
  it("collapses a newline-separated value to one line", () => {
    expect(oneLine("Jira error:\nno transition to In Review")).toBe("Jira error: no transition to In Review");
  });

  it("collapses a \\r\\n line break the same way", () => {
    expect(oneLine("502 Bad Gateway:\r\n  upstream\r\n  timed out")).toBe("502 Bad Gateway: upstream timed out");
  });

  it("collapses any other run of whitespace, and trims the ends", () => {
    expect(oneLine("  a   b\t\tc  ")).toBe("a b c");
  });

  it("sanitizes before collapsing, like sanitize does", () => {
    expect(oneLine("\u001b[31mred\u001b[0m\ntext\r")).toBe("red text");
  });
});
