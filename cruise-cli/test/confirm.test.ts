import { PassThrough, Readable } from "node:stream";
import { describe, expect, it } from "vitest";
import { confirmByTyping, confirmYesNo } from "../src/commands/confirm.js";

const typed = (...lines: string[]) => ({ input: Readable.from(lines), output: new PassThrough() });

describe("confirmByTyping", () => {
  it("goes on when the key is typed, in any case and with spaces around it", async () => {
    await expect(confirmByTyping("ACME-2291", typed("ACME-2291\n"))).resolves.toBe(true);
    await expect(confirmByTyping("ACME-2291", typed("  acme-2291 \n"))).resolves.toBe(true);
  });

  it("stops on anything else", async () => {
    await expect(confirmByTyping("ACME-2291", typed("y\n"))).resolves.toBe(false);
    await expect(confirmByTyping("ACME-2291", typed("ACME-2292\n"))).resolves.toBe(false);
  });

  it("stops when the input ends before an answer", async () => {
    await expect(confirmByTyping("ACME-2291", typed())).resolves.toBe(false);
  });

  it("asks on the output", async () => {
    const io = typed("ACME-2291\n");
    let asked = "";
    io.output.on("data", (chunk) => (asked += String(chunk)));
    await confirmByTyping("ACME-2291", io);
    expect(asked).toBe("Type ACME-2291 to confirm: ");
  });

  it("asks without the escape sequences a key from the portal may carry", async () => {
    const io = typed("ACME-2291\n");
    let asked = "";
    io.output.on("data", (chunk) => (asked += String(chunk)));
    await confirmByTyping("ACME-2291\u001b]0;pwned\u0007", io);
    expect(asked).toBe("Type ACME-2291 to confirm: ");
  });
});

describe("confirmYesNo", () => {
  it("goes on for y or yes, in any case", async () => {
    await expect(confirmYesNo("Merge?", typed("y\n"))).resolves.toBe(true);
    await expect(confirmYesNo("Merge?", typed(" YES \n"))).resolves.toBe(true);
  });

  it("stops on anything else, an empty answer and the end of the input included", async () => {
    await expect(confirmYesNo("Merge?", typed("\n"))).resolves.toBe(false);
    await expect(confirmYesNo("Merge?", typed("no\n"))).resolves.toBe(false);
    await expect(confirmYesNo("Merge?", typed())).resolves.toBe(false);
  });

  it("asks on the output", async () => {
    const io = typed("y\n");
    let asked = "";
    io.output.on("data", (chunk) => (asked += String(chunk)));
    await confirmYesNo("Merge?", io);
    expect(asked).toBe("Merge? [y/N] ");
  });
});
