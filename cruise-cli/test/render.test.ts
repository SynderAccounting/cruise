import { describe, expect, it } from "vitest";
import { renderTable } from "../src/render/table.js";
import { ago, formatUtc, relative } from "../src/render/time.js";

const now = Date.parse("2026-10-02T12:00:00Z");

describe("relative", () => {
  it("rounds down to days, hours or minutes", () => {
    expect(relative("2026-10-02T11:55:30Z", now)).toBe("4m");
    expect(relative("2026-10-02T09:00:00Z", now)).toBe("3h");
    expect(relative("2026-09-30T12:00:00Z", now)).toBe("2d");
  });

  it("is 'now' under a minute and empty when missing or unreadable", () => {
    expect(relative("2026-10-02T11:59:40Z", now)).toBe("now");
    expect(relative(null, now)).toBe("");
    expect(relative("not a date", now)).toBe("");
  });
});

describe("ago", () => {
  it("is 'just now' under a minute, '<relative> ago' otherwise", () => {
    expect(ago("2026-10-02T11:59:40Z", now)).toBe("just now");
    expect(ago("2026-10-02T11:55:30Z", now)).toBe("4m ago");
  });

  it("is empty when missing or unreadable", () => {
    expect(ago(null, now)).toBe("");
    expect(ago("not a date", now)).toBe("");
  });
});

describe("formatUtc", () => {
  it("prints a UTC timestamp to the minute", () => {
    expect(formatUtc("2026-10-02T11:20:45Z")).toBe("2026-10-02 11:20 UTC");
    expect(formatUtc(null)).toBe("");
  });
});

describe("renderTable", () => {
  const rows = [
    { key: "ACME-1", phase: "IMPLEMENT", summary: "Short" },
    { key: "ACME-22", phase: "QA", summary: "A rather long summary that keeps going" },
  ];
  const columns = [
    { header: "KEY", value: (r: (typeof rows)[number]) => r.key },
    { header: "PHASE", value: (r: (typeof rows)[number]) => r.phase },
    { header: "SUMMARY", value: (r: (typeof rows)[number]) => r.summary },
  ];

  it("pads every column but the last and never leaves trailing spaces", () => {
    expect(renderTable(columns, rows)).toBe(
      ["KEY      PHASE      SUMMARY", "ACME-1   IMPLEMENT  Short", "ACME-22  QA         A rather long summary that keeps going"].join("\n"),
    );
  });

  it("cuts lines to the given width with an ellipsis", () => {
    const lines = renderTable(columns, rows, { width: 30 }).split("\n");
    expect(lines[2]).toBe("ACME-22  QA         A rather …");
    expect(lines[2].length).toBe(30);
  });

  it("measures and prints each cell as the terminal shows it: no escape sequences, control characters or line breaks", () => {
    const shown = [
      { key: "ACME-1", phase: "\u001b[1mIMPLEMENT\u001b[0m", summary: "Two\nlines\u0007" },
      { key: "ACME-22", phase: "QA", summary: "Short" },
    ];
    expect(renderTable(columns, shown)).toBe(["KEY      PHASE      SUMMARY", "ACME-1   IMPLEMENT  Two lines", "ACME-22  QA         Short"].join("\n"));
  });
});
