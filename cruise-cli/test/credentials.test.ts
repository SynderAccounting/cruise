import { mkdir, mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  CredentialsStore,
  NO_SERVER,
  credentialsPath,
  normalizeServerUrl,
  resolveServer,
} from "../src/config/credentials.js";
import { CliError } from "../src/errors.js";

let dir: string;
let store: CredentialsStore;

beforeEach(async () => {
  dir = await mkdtemp(join(tmpdir(), "cruise-cli-"));
  store = new CredentialsStore(join(dir, "nested", "credentials.json"));
});

afterEach(async () => {
  await rm(dir, { recursive: true, force: true });
});

describe("credentialsPath", () => {
  it("prefers CRUISE_CONFIG_DIR, then XDG_CONFIG_HOME, then ~/.config", () => {
    expect(credentialsPath({ CRUISE_CONFIG_DIR: "/tmp/cfg" })).toBe("/tmp/cfg/credentials.json");
    expect(credentialsPath({ XDG_CONFIG_HOME: "/tmp/xdg" })).toBe("/tmp/xdg/cruise/credentials.json");
    expect(credentialsPath({})).toMatch(/\.config\/cruise\/credentials\.json$/);
  });
});

describe("normalizeServerUrl", () => {
  it("drops a trailing slash and surrounding whitespace and keeps the origin", () => {
    expect(normalizeServerUrl("https://cruise.example.com/")).toBe("https://cruise.example.com");
    expect(normalizeServerUrl("  https://cruise.example.com/  ")).toBe("https://cruise.example.com");
    expect(normalizeServerUrl("http://localhost:5173")).toBe("http://localhost:5173");
  });

  it("rejects anything but http(s)", () => {
    expect(() => normalizeServerUrl("ftp://x")).toThrow('Invalid server URL "ftp://x": use http(s)://host[:port]');
    expect(() => normalizeServerUrl("not a url")).toThrow("Invalid server URL");
    expect(() => normalizeServerUrl("   ")).toThrow("Invalid server URL");
  });
});

describe("CredentialsStore", () => {
  const creds = { accessToken: "a", refreshToken: "r", email: "kate@acme.example" };

  it("starts empty when the file does not exist", async () => {
    expect(await store.get("https://portal.test")).toBeUndefined();
    expect(await store.currentServer()).toBeUndefined();
  });

  it("saves per server and writes a private file", async () => {
    await store.set("https://portal.test", creds);

    expect(await store.get("https://portal.test")).toEqual(creds);
    expect(await store.currentServer()).toBeUndefined();
    await store.setCurrent("https://portal.test");
    expect(await store.currentServer()).toBe("https://portal.test");
    const path = join(dir, "nested", "credentials.json");
    expect(JSON.parse(await readFile(path, "utf8"))).toEqual({
      currentServer: "https://portal.test",
      servers: { "https://portal.test": creds },
    });
    if (process.platform !== "win32") {
      expect((await stat(path)).mode & 0o777).toBe(0o600);
      expect((await stat(join(dir, "nested"))).mode & 0o777).toBe(0o700);
    }
  });

  it("removes one server and keeps the default pointer", async () => {
    await store.set("https://a.test", creds);
    await store.set("https://b.test", creds);
    await store.setCurrent("https://b.test");

    await store.remove("https://b.test");

    expect(await store.get("https://b.test")).toBeUndefined();
    expect(await store.get("https://a.test")).toEqual(creds);
    expect(await store.currentServer()).toBe("https://b.test");
    await store.clearCurrent("https://a.test");
    expect(await store.currentServer()).toBe("https://b.test");
    await store.clearCurrent("https://b.test");
    expect(await store.currentServer()).toBeUndefined();
  });

  it("a refresh-style set does not move the default", async () => {
    await store.set("https://a.test", creds);
    await store.setCurrent("https://a.test");

    await store.set("https://b.test", creds);

    expect(await store.currentServer()).toBe("https://a.test");
  });

  it("logout when never logged in writes nothing", async () => {
    await store.remove("https://nobody.test");

    await expect(stat(join(dir, "nested", "credentials.json"))).rejects.toMatchObject({ code: "ENOENT" });
  });

  it("a corrupt file is a clear error naming the path", async () => {
    const path = join(dir, "nested", "credentials.json");
    await mkdir(join(dir, "nested"), { recursive: true });

    for (const content of ['{"servers":[]}', '{"currentServer":42}', "not json", '{"servers":{"https://x":{}}}']) {
      await writeFile(path, content);
      await expect(store.get("https://portal.test")).rejects.toBeInstanceOf(CliError);
      await expect(store.get("https://portal.test")).rejects.toThrow(`Cannot parse ${path}`);
    }
  });
});

describe("resolveServer", () => {
  it("takes the flag, then CRUISE_URL, then the last login, and assumes no address", async () => {
    expect(await resolveServer("http://flag.test/", { CRUISE_URL: "http://env.test" }, store)).toBe("http://flag.test");
    expect(await resolveServer(undefined, { CRUISE_URL: "http://env.test" }, store)).toBe("http://env.test");
    await store.set("http://saved.test", { accessToken: "a", refreshToken: "r", email: "e" });
    await store.setCurrent("http://saved.test");
    expect(await resolveServer(undefined, {}, store)).toBe("http://saved.test");
    await store.remove("http://saved.test");
    expect(await resolveServer(undefined, {}, store)).toBe("http://saved.test");
    await store.clearCurrent("http://saved.test");
    await expect(resolveServer(undefined, {}, store)).rejects.toThrow(new CliError(NO_SERVER));
  });

  it("a blank flag and a blank CRUISE_URL name no address", async () => {
    await expect(resolveServer(" ", { CRUISE_URL: " " }, store)).rejects.toThrow(new CliError(NO_SERVER));
  });
});
