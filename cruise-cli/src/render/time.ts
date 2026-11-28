const UNITS: Array<[number, string]> = [
  [86_400_000, "d"],
  [3_600_000, "h"],
  [60_000, "m"],
];

/** "5m", "3h", "2d"; "now" under a minute; "" for a missing or unreadable value. */
export function relative(iso: string | null | undefined, now: number = Date.now()): string {
  if (!iso) return "";
  const at = Date.parse(iso);
  if (Number.isNaN(at)) return "";
  const diff = Math.max(0, now - at);
  for (const [ms, suffix] of UNITS) if (diff >= ms) return `${Math.floor(diff / ms)}${suffix}`;
  return "now";
}

/** "<relative> ago"; "just now" under a minute; "" for a missing or unreadable value. */
export function ago(iso: string | null | undefined, now: number = Date.now()): string {
  const rel = relative(iso, now);
  if (!rel) return "";
  return rel === "now" ? "just now" : `${rel} ago`;
}

/** "2026-10-02 11:20 UTC"; "" for a missing or unreadable value. */
export function formatUtc(iso: string | null | undefined): string {
  if (!iso) return "";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "";
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getUTCFullYear()}-${pad(date.getUTCMonth() + 1)}-${pad(date.getUTCDate())} ${pad(date.getUTCHours())}:${pad(date.getUTCMinutes())} UTC`;
}
