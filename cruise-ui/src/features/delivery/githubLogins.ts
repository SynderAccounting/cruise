/** A login as GitHub needs it: trimmed, without the `@` people type out of habit. */
export function normalizeLogin(login: string): string {
  return login.trim().replace(/^@+/, "");
}

/** The stored comma-separated setting, as a list of logins. */
export function splitLogins(raw: string): string[] {
  return raw
    .split(",")
    .map(normalizeLogin)
    .filter((s) => s.length > 0);
}
