import type { SettingsViewEntry } from "./api";
import { builtInDefault } from "./fieldMeta";

/** How the settings pages read, show and check a stored value — a string, whatever the key holds. */

/** A schedule setting is stored in ms but shown and typed in minutes. */
export function msToMin(ms: string): string {
  if (ms.trim() === "") return "";
  const n = Number(ms);
  return Number.isFinite(n) ? String(n / 60000) : ms;
}

export function minToMs(min: string): string {
  if (min.trim() === "") return "";
  const n = Number(min);
  return Number.isFinite(n) ? String(Math.round(n * 60000)) : min;
}

/** [value] parsed as JSON; undefined when it is not JSON. */
export function parseJson(value: string): unknown {
  try {
    return JSON.parse(value);
  } catch {
    return undefined;
  }
}

/** A stored JSON value as an editor shows it: indented, so a person can find the key they came for. */
export function prettyJson(value: string): string {
  if (!value) return "";
  const parsed = parseJson(value);
  return parsed === undefined ? value : JSON.stringify(parsed, null, 2);
}

/** What stops a JSON value from being saved: not JSON at all (empty is allowed — the key's default applies). */
export function jsonProblem(value: string): string | null {
  if (!value.trim()) return null;
  return parseJson(value) === undefined ? "Invalid JSON — fix before saving." : null;
}

/**
 * Whether a switch's stored [value] reads as on, the way the server reads it: "true" or "1", any case; none, or a blank
 * one, is unset — [fallback], its default, applies.
 */
export function isOn(value: string | null | undefined, fallback: boolean): boolean {
  const read = value?.trim().toLowerCase() ?? "";
  return read === "" ? fallback : read === "true" || read === "1";
}

/** The editors of `SettingEditor` that are one field carrying the id they are given: what a row's label can point at. */
const SINGLE_FIELD = new Set(["TOGGLE", "NUMBER", "MINUTES_FROM_MS", "SECRET", "TEXT", "JSON", "MARKDOWN"]);

/** Whether [editor] is one field with the row's id; a custom editor or a list of choices is several, named as a group. */
export function isSingleField(editor: string): boolean {
  return SINGLE_FIELD.has(editor);
}

/** [text] cut to a row's width. */
function short(text: string): string {
  return text.length > 60 ? `${text.slice(0, 59)}…` : text;
}

/**
 * Settings whose empty value is a choice of its own — no sync label, no label put on an issue when work starts, no
 * frontend folders, no bot reviewers, no dev-testing label — rather than "use the default": the server's
 * `DeliverySettingsResolver.EMPTY_IS_A_VALUE`. Saved empty, a project's own value of one still applies.
 */
export const EMPTY_IS_A_VALUE: ReadonlySet<string> = new Set([
  "delivery.qa-dev-testing-label",
  "delivery.jira-sync-label",
  "delivery.jira-ai-label",
  "delivery.frontend-paths",
  "delivery.reviewers-bots",
]);

/** How an engine's sign-in method reads: the server takes it in any case (`apikey`, `apiKey`, `api_key`). */
function methodLabel(method: string): string {
  const read = method.trim().toLowerCase();
  if (read === "apikey" || read === "api_key") return "API key";
  if (read === "subscription") return "Subscription";
  return method;
}

/** One part of a JSON value, short: a list of names as the names, a provider-and-model pair as both, else its JSON, cut. */
function compact(value: unknown): string {
  if (value === null || value === undefined) return "";
  if (typeof value === "string") return short(value);
  if (Array.isArray(value)) {
    if (value.every((item) => item === null || typeof item !== "object")) return short(value.map(String).join(", "));
    return value.length === 1 ? "1 item" : `${value.length} items`;
  }
  if (typeof value === "object") {
    const o = value as Record<string, unknown>;
    if (typeof o.provider === "string") return [o.provider, o.model].filter(Boolean).join(" · ");
    if (typeof o.method === "string" && Object.keys(o).length === 1) return methodLabel(o.method);
  }
  return short(JSON.stringify(value));
}

/**
 * A JSON value as a short list of name → value pairs, the way a row shows it without opening the editor: an object's
 * entries, or a list's items on one line. Null when the value is not JSON, or a plain one.
 */
export function jsonSummary(value: string): Array<[string, string]> | null {
  const parsed = parseJson(value);
  if (Array.isArray(parsed)) return parsed.length === 0 ? [["", "none"]] : [["", compact(parsed)]];
  if (parsed && typeof parsed === "object") {
    const entries = Object.entries(parsed as Record<string, unknown>);
    return entries.length === 0 ? [["", "none"]] : entries.map(([name, part]) => [name, compact(part)]);
  }
  return null;
}

/** What a key's editor needs to know of the other keys on its page: their values as they apply. */
export interface RelatedValues {
  /** `delivery.jira-project-key`: the ready-status picker lists this project's statuses. */
  jiraProjectKey: string;
  /**
   * `delivery.auto-jira-transitions-enabled` as it applies — its value, else its default (on): off, the status map is not
   * applied, and its editor says so.
   */
  autoTransitions: boolean;
  /**
   * What S3 still lacks before a document can be kept there, by its fields' names — Access key, Secret key, Region,
   * Bucket — and none when it is all set. The server holds the same four (S3StorageConfig.usable).
   */
  s3Missing: string[];
  /** Whether both AWS keys are set: S3's other fields wait for them. */
  s3Access: boolean;
}

/** The settings S3 cannot be reached without, each with the name its field has. */
const S3_NEEDS: Array<[key: string, label: string]> = [
  ["delivery.s3.access-key", "Access key"],
  ["delivery.s3.secret-key", "Secret key"],
  ["delivery.s3.region", "Region"],
  ["delivery.s3.bucket", "Bucket"],
];

/** S3's other fields: nothing to fill in before the AWS keys are there. */
const S3_AFTER_ACCESS = new Set(["delivery.s3.region", "delivery.s3.bucket", "delivery.s3.folder"]);

/** The key of the choice of where documents are kept, and its S3 option. */
export const DOC_STORAGE_TARGETS = "delivery.doc-storage-targets";
export const S3_TARGET = "S3";

/**
 * [entries] as the editors of the other keys need them. [isSet] says whether a key has a value now, and [valueNow] what it
 * is — the saved one unless the page tells otherwise: the settings page counts a value typed and not saved yet, so S3's
 * fields open as its keys are entered, and the status pickers list the statuses of a Jira project key just picked.
 */
export function relatedValues(
  entries: SettingsViewEntry[],
  isSet: (entry: SettingsViewEntry) => boolean = (entry) => entry.hasValue,
  valueNow: (entry: SettingsViewEntry) => string = (entry) => entry.value ?? "",
): RelatedValues {
  const valueOf = (key: string) => {
    const entry = entries.find((candidate) => candidate.key === key);
    return entry ? valueNow(entry) : "";
  };
  const on = (key: string) => isOn(valueOf(key), builtInDefault(key) === "true");
  const has = (key: string) => entries.some((entry) => entry.key === key && isSet(entry));
  return {
    jiraProjectKey: valueOf("delivery.jira-project-key"),
    autoTransitions: on("delivery.auto-jira-transitions-enabled"),
    s3Missing: S3_NEEDS.filter(([key]) => !has(key)).map(([, label]) => label),
    s3Access: has("delivery.s3.access-key") && has("delivery.s3.secret-key"),
  };
}

/** "Access key", "Access key and Secret key", "Access key, Secret key and Region". */
function listed(names: string[]): string {
  return names.length < 2 ? names.join("") : `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`;
}

/**
 * Why [option] of [key] cannot be picked now, or null when it can. Only S3 for documents has a reason: it is not a choice
 * until S3 can be reached, and the sentence names what is still empty.
 */
export function optionBlocked(key: string, option: string, related: RelatedValues): string | null {
  if (key !== DOC_STORAGE_TARGETS || option !== S3_TARGET || related.s3Missing.length === 0) return null;
  const them = related.s3Missing.length === 1 ? "it" : "them";
  return `Not available yet: set ${listed(related.s3Missing)} in Files first. Without ${them} a document has nowhere to go.`;
}

/** What a picked [option] of [key] is missing, or null: S3 chosen earlier while its settings are not all there. */
export function optionIncomplete(key: string, option: string, related: RelatedValues): string | null {
  if (key !== DOC_STORAGE_TARGETS || option !== S3_TARGET || related.s3Missing.length === 0) return null;
  const are = related.s3Missing.length === 1 ? "is" : "are";
  return `${listed(related.s3Missing)} ${are} not set in Files: a document cannot be written to S3 until then.`;
}

/** Why the field of [key] waits, or undefined when it does not: S3's region, bucket and folder come after the AWS keys. */
export function fieldBlocked(key: string, related: RelatedValues): string | undefined {
  if (!S3_AFTER_ACCESS.has(key) || related.s3Access) return undefined;
  return "Set the Access key and the Secret key first: without them S3 cannot be reached.";
}

