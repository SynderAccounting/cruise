import { apiErrorMessage } from "@/shared/api/errorMessage";
import { cn } from "@/shared/ui/utils";
import { tokensApi, type SingleTestResult } from "./api";
import type { LinkResult } from "./SignInMethods";

/**
 * What My profile's parts share besides components: its buttons' and fields' classes — touch sizes (44 px) below the
 * desktop width, where the page is used with a finger — the tones of a state line, and what a token's test came back with.
 */

export type ButtonKind = "secondary" | "primary" | "ghost" | "danger" | "solidDanger";

/** A button of the page: 44 px high on a phone or tablet, 36 px on a computer. */
export function buttonClass(kind: ButtonKind = "secondary", className?: string): string {
  return cn(
    "inline-flex h-11 shrink-0 items-center justify-center gap-1.5 whitespace-nowrap rounded-lg border px-4 text-sm font-medium transition-colors disabled:opacity-50 desktop:h-9 desktop:px-3.5",
    kind === "secondary" && "border-border-strong bg-surface text-fg hover:bg-sunken",
    kind === "primary" && "border-accent bg-accent text-white hover:bg-blue-700 dark:hover:bg-blue-500",
    kind === "ghost" && "border-transparent bg-transparent text-muted hover:bg-sunken hover:text-fg",
    kind === "danger" && "border-transparent bg-transparent text-danger hover:bg-red-50",
    kind === "solidDanger" && "border-red-600 bg-red-600 text-white hover:bg-red-700 dark:hover:bg-red-500",
    className,
  );
}

/** A text field of the page, the same height as its buttons. */
export const INPUT_CLASS =
  "h-11 w-full min-w-0 rounded-lg border border-control-border bg-surface px-3 text-[15px] text-fg placeholder:text-faint focus:border-blue-500 focus:outline-none focus:ring-2 focus:ring-blue-500 tablet:text-sm desktop:h-9";

export const LABEL_CLASS = "text-[13px] font-medium text-muted";

/** What the shell hands My profile on the way back from linking a sign-in service (`?signInMethods=…`, in Layout). */
export interface ProfileLocationState {
  linkResult?: LinkResult;
}

export type Tone = "ok" | "warn" | "none";

/** The id of a project's row in GitHub tokens, which the role's "Add a token" scrolls to. */
export function tokenRowId(projectId: string): string {
  return `token-row-${projectId}`;
}

// ── A token's test ─────────────────────────────────────────────────────────────

/**
 * What the last Test of a project's token came back with, kept on the page only — the server does not remember it: works,
 * failed with the server's reason, nothing to test, or the test itself could not run.
 */
export type TokenTest =
  | { state: "testing" }
  | { state: "works" }
  | { state: "failed"; reason: string }
  | { state: "none"; reason: string }
  | { state: "error"; reason: string };

/** The page's last test of each project's token, by project id. */
export type TokenTests = Record<string, TokenTest | undefined>;

function outcomeOf(result: SingleTestResult): TokenTest {
  if (result.status === "OK") return { state: "works" };
  if (result.status === "NOT_CONFIGURED") return { state: "none", reason: result.reason ?? "No token is saved for this project to test." };
  return { state: "failed", reason: result.reason ?? "GitHub did not accept the token, and gave no reason." };
}

/** Tests project [projectId]'s saved token; never throws — a test that could not run says why. */
export async function testProjectToken(projectId: string): Promise<TokenTest> {
  try {
    return outcomeOf(await tokensApi.testGithub({ projectId }));
  } catch (err) {
    return { state: "error", reason: apiErrorMessage(err, "Could not test the token.") };
  }
}
