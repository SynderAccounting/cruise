import { spawn } from "node:child_process";

/** Opens the URL in the default browser; resolves false when that is not possible, and the caller has printed the URL anyway. */
export function openBrowser(url: string, platform: NodeJS.Platform = process.platform): Promise<boolean> {
  // cmd.exe reads an unquoted `&` as a command separator, and the sign-in URL has one between port and state.
  const [command, args]: [string, string[]] =
    platform === "darwin"
      ? ["open", [url]]
      : platform === "win32"
        ? ["cmd", ["/c", "start", "", url.replace(/&/g, "^&")]]
        : ["xdg-open", [url]];
  return new Promise((resolve) => {
    try {
      const child = spawn(command, args, { stdio: "ignore", detached: true });
      child.on("error", () => resolve(false));
      child.on("spawn", () => {
        child.unref();
        resolve(true);
      });
    } catch {
      resolve(false);
    }
  });
}
