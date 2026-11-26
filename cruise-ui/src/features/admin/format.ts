/** "Jun 4, 2026". */
export function formatDate(iso: string | null): string {
  return iso ? new Date(iso).toLocaleDateString(undefined, { month: "short", day: "numeric", year: "numeric" }) : "—";
}

/** The host of a website, for a compact display ("acme.example" instead of "https://acme.example/"). */
export function hostOf(website: string | null): string | null {
  if (!website) return null;
  try {
    return new URL(website).host;
  } catch {
    return website;
  }
}

/** "5 minutes ago", "3 days ago" — People's Last active column, "—" before a person's first activity. */
export function relativeTime(iso: string | null): string {
  if (!iso) return "—";
  const diffMs = Date.now() - new Date(iso).getTime();
  const abs = Math.abs(diffMs);
  const minute = 60_000;
  const hour = 3_600_000;
  const day = 86_400_000;
  if (abs < minute) return "just now";
  if (abs < hour) {
    const n = Math.round(abs / minute);
    return `${n} minute${n === 1 ? "" : "s"} ago`;
  }
  if (abs < day) {
    const n = Math.round(abs / hour);
    return `${n} hour${n === 1 ? "" : "s"} ago`;
  }
  const days = Math.round(abs / day);
  if (days < 30) return `${days} day${days === 1 ? "" : "s"} ago`;
  return formatDate(iso);
}
