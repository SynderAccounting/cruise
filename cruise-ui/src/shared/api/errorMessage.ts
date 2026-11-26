import axios from "axios";

/**
 * A message for a failed API call that actually says what happened.
 *
 * Falls through three cases, because they have different causes and different fixes:
 * 1. the server's own `message` — our error advice always sends one;
 * 2. an HTTP status with whatever the body carried — a proxy error page (nginx 502/504, a WAF block) has
 *    no `message` field, and without the status the caller cannot tell it apart from case 1;
 * 3. no response at all — the request never completed, which is neither of the above.
 */
export function apiErrorMessage(error: unknown, fallback: string): string {
  if (axios.isAxiosError(error)) {
    if (!error.response) {
      return `${fallback}\n\nNo response from the server — the request never completed (${error.code ?? "network error"}).`;
    }
    const { status, statusText, data } = error.response;
    const message = typeof data === "object" && data !== null ? (data as { message?: string }).message : undefined;
    if (message) return message;
    // Strip markup so an HTML error page reads as one line ("504 Gateway Time-out nginx").
    const body = typeof data === "string" ? data.replace(/<[^>]*>/g, " ").replace(/\s+/g, " ").trim().slice(0, 200) : "";
    return `${fallback}\n\nHTTP ${status}${statusText ? ` ${statusText}` : ""}${body ? ` — ${body}` : ""}`;
  }
  return error instanceof Error ? `${fallback}\n\n${error.message}` : fallback;
}


/** The code of a refused API call (`{message, code}`): "SHARED_ACCOUNT", "ORGANIZATION_LIMIT" …; undefined for anything else. */
export function apiErrorCode(error: unknown): string | undefined {
  if (!axios.isAxiosError(error)) return undefined;
  const code = (error.response?.data as { code?: unknown } | undefined)?.code;
  return typeof code === "string" ? code : undefined;
}
