import { sanitize } from "./watch/sanitize.js";

/** An error the command reports on stderr with a chosen exit code; `status` carries the HTTP status when there was one. */
export class CliError extends Error {
  constructor(
    message: string,
    readonly exitCode: number = 1,
    readonly status?: number,
  ) {
    super(message);
    this.name = "CliError";
  }
}

/**
 * The portal gave no answer in time: none at all, or the body stopped arriving. It may still be doing what it was
 * asked, so a caller that changed something looks before trying again.
 */
export class PortalTimeoutError extends CliError {
  constructor(server: string, timeoutMs: number) {
    super(`Cannot reach ${server}: no response within ${timeoutMs / 1000} s`, 1);
    this.name = "PortalTimeoutError";
  }
}

/**
 * The connection dropped while the portal's answer was arriving. The portal had started to answer, so it may have done
 * what it was asked: a caller that changed something looks before trying again.
 */
export class PortalAnswerLostError extends CliError {
  constructor(server: string, cause: string) {
    super(`Lost the connection to ${server} while reading its answer: ${cause}`, 1);
    this.name = "PortalAnswerLostError";
  }
}

/**
 * The proxy in front of the portal answered 502 or 504 with a page of its own: it lost the portal (a restart, a crash)
 * or gave up waiting (nginx allows 60 s) while the request may have gone on. The portal's own 502, a JSON body saying
 * that Jira or GitHub refused, is its verdict and stays a plain `CliError`.
 */
export class PortalGatewayError extends CliError {
  constructor(message: string, status: number) {
    super(message, 1, status);
    this.name = "PortalGatewayError";
  }
}

/**
 * The call failed, yet the portal may have done what it was asked: the CLI stopped waiting, the connection dropped
 * while the answer arrived, or the proxy in front of the portal gave up on it while the request went on.
 */
export function outcomeUnknown(error: unknown): boolean {
  return error instanceof PortalTimeoutError || error instanceof PortalAnswerLostError || error instanceof PortalGatewayError;
}

/** No usable sign-in: `AuthRequiredError`, or the portal refusing CRUISE_TOKEN. Exit code 2 either way. */
export function signInRefused(error: unknown): boolean {
  return error instanceof CliError && error.exitCode === 2;
}

/**
 * Looks at the task again after a call whose outcome is unknown. A look that fails too leaves the outcome unknown,
 * which `uncertain` says; a refused sign-in is passed on as is.
 */
export async function recheck<T>(look: () => Promise<T>, uncertain: string): Promise<T> {
  try {
    return await look();
  } catch (error) {
    if (signInRefused(error)) throw error;
    throw new CliError(uncertain);
  }
}

/** No usable credentials for the server: exit code 2 so scripts can tell "sign in" from "something broke". */
export class AuthRequiredError extends CliError {
  constructor(server: string) {
    super(`Not logged in to ${server}. Run \`cruise login\`.`, 2);
    this.name = "AuthRequiredError";
  }
}

/**
 * What a command that ended in `error` prints on stderr, and the exit code it leaves: a CliError's message, any other
 * error's stack. Either may carry the portal's text, so neither keeps its escape sequences.
 */
export function failure(error: unknown): { message: string; exitCode: number } {
  if (error instanceof CliError) return { message: sanitize(error.message), exitCode: error.exitCode };
  return { message: sanitize((error as Error | null | undefined)?.stack ?? String(error)), exitCode: 1 };
}
