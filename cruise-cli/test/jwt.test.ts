import { describe, expect, it } from "vitest";
import { expiresAt, expiresWithin } from "../src/api/jwt.js";
import { fakeJwt } from "./fixtures.js";

describe("expiresAt", () => {
  it("reads exp (seconds) as milliseconds", () => {
    expect(expiresAt(fakeJwt({ sub: "kate@acme.example", exp: 1_800_000_000 }))).toBe(1_800_000_000_000);
  });

  it("is 0 for a token it cannot read", () => {
    expect(expiresAt("garbage")).toBe(0);
    expect(expiresAt("a.!!!.c")).toBe(0);
    expect(expiresAt(fakeJwt({ sub: "no-exp" }))).toBe(0);
  });
});

describe("expiresWithin", () => {
  const now = 1_700_000_000_000;

  it("is true inside the window and false outside it", () => {
    expect(expiresWithin(fakeJwt({ exp: now / 1000 + 10 }), 30_000, now)).toBe(true);
    expect(expiresWithin(fakeJwt({ exp: now / 1000 + 3600 }), 30_000, now)).toBe(false);
  });

  it("treats an unreadable token as expired", () => {
    expect(expiresWithin("garbage", 30_000, now)).toBe(true);
  });
});
