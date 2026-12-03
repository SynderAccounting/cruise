/** The delivery guide's popup title, which the popup shows too while the guide downloads. */
export const DELIVERY_GUIDE_TITLE = "AI Delivery Pipeline — how it works";

/** Where the guide says how to install the command line: an HTML comment, which the Markdown renderer leaves out. */
export const CLI_INSTALL_MARKER = "<!-- cli-install -->";

/** The steps the guide shows when the platform has none of its own. */
export const GENERIC_CLI_INSTALL = [
  "**Install** — Node 22 or newer, and the CLI package from your portal's administrator (`cruise-cli-<version>.tgz`):",
  "",
  "```bash",
  "npm install -g ./cruise-cli-<version>.tgz",
  "cruise --url <this portal's address> login   # opens the browser: the portal's sign-in",
  "```",
].join("\n");

/** [guide] with its install marker replaced by [cliInstall] — the platform's Markdown — or by the generic steps. */
export function withCliInstall(guide: string, cliInstall: string | null | undefined): string {
  const steps = cliInstall?.trim() || GENERIC_CLI_INSTALL;
  return guide.replace(CLI_INSTALL_MARKER, () => steps);
}
