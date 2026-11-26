import type { ClaudePauseKind, ClaudeSource } from "./api";

/** When a pause began, as the pages say it: "Oct 30, 14:02". */
export function pausedOn(iso: string): string {
  return new Date(iso).toLocaleString("en-US", { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", hour12: false });
}

/**
 * How long a pause lasts, for a manager: until the moment it ends by itself ([resumeAt]) — Resume ends it sooner — or, with
 * none, until a manager resumes it.
 */
export function pauseText(resumeAt: string | null): string {
  return resumeAt ? `Paused — resumes by itself at ${pausedOn(resumeAt)}, or Resume now` : "Paused until a manager resumes it";
}

/** Where a project's Claude runs sign in, in a few words: its organization's token, its own, none. */
export function sourceText(source: ClaudeSource, last4: string | null, owner: string | null): string {
  switch (source) {
    case "ORG":
      return "From organization";
    case "PROJECT":
      return `Own token …${last4 ?? "????"}${owner ? ` · owner ${owner}` : ""}`;
    case "NONE":
      return "None";
  }
}

/** Where a project's API key comes from, in a few words: its organization's key, its own, none. */
export function keySourceText(source: ClaudeSource, last4: string | null): string {
  switch (source) {
    case "ORG":
      return "API key from organization";
    case "PROJECT":
      return `Own API key …${last4 ?? "????"}`;
    case "NONE":
      return "API key: none";
  }
}

/** Why a credential is paused, in a few words: a subscription's usage limit or refused token, or what befell an API key. */
export function pauseWhy(kind: ClaudePauseKind | undefined): string {
  switch (kind) {
    case "CREDIT":
      return "Credit balance ran out";
    case "INVALID_KEY":
      return "Key refused as invalid";
    case "RATE_LIMIT":
      return "Rate limit or overload";
    case "INVALID_TOKEN":
      return "Token refused as invalid";
    default:
      return "Usage limit reached";
  }
}
