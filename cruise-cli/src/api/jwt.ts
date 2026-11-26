/** Milliseconds since the epoch when the token's `exp` claim says it expires; 0 when the token cannot be read. */
export function expiresAt(token: string): number {
  const parts = token.split(".");
  if (parts.length < 2) return 0;
  try {
    const payload = JSON.parse(Buffer.from(parts[1], "base64url").toString("utf8")) as { exp?: unknown };
    return typeof payload.exp === "number" ? payload.exp * 1000 : 0;
  } catch {
    return 0;
  }
}

/** Whether the token expires within `ms` from `now`; an unreadable token counts as expired. */
export function expiresWithin(token: string, ms: number, now: number = Date.now()): boolean {
  return expiresAt(token) - now <= ms;
}
