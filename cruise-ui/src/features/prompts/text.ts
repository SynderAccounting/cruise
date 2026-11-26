import { phaseLabel } from "@/features/delivery/phaseLabels";
import type { PromptKey, PromptPlaceholder, PromptSource, TaskPromptRun } from "./api";

/** The task a preview renders a prompt for: picked once on the page, kept for every card's Preview. */
export interface PreviewTask {
  id: string;
  issueKey: string;
  summary: string | null;
  phase: string;
}

/** The longest template the server takes. */
export const PROMPT_MAX_CHARS = 40_000;

/** A text with every line ending as "\n" — what a textarea hands back, whatever it was given. */
export const lf = (text: string) => text.replace(/\r\n?/g, "\n");

/**
 * A text as the server keeps it: line ends as "\n", nothing blank after the last line of text nor before the first — so
 * a draft that differs from the saved text only there is no change.
 */
export function normalizePrompt(text: string): string {
  const lines = lf(text).trimEnd().split("\n");
  const first = lines.findIndex((line) => line.trim() !== "");
  return first < 0 ? "" : lines.slice(first).join("\n");
}

/** A prompt's name where the server's title is not at hand: a run's templates name their keys only. */
export const PROMPT_KEY_TITLES: Record<PromptKey, string> = {
  RESEARCH: "Research",
  DESIGN: "Design",
  PLAN: "Plan",
  IMPLEMENT: "Implement",
  REVIEW: "Review",
  PROJECT_RULES: "Project rules",
};

export function promptKeyTitle(key: string): string {
  return PROMPT_KEY_TITLES[key as PromptKey] ?? phaseLabel(key);
}

/** "Built-in", "Built-in · 9f2c41d07ab3", "Organization v2", "Project v3". */
export function templateRefText(ref: { source: PromptSource | "TASK"; version?: number | null; hash?: string | null }): string {
  if (ref.source === "TASK") return ref.version == null ? "This task's own" : `This task's own v${ref.version}`;
  if (ref.source === "BUILTIN") return ref.hash ? `Built-in · ${ref.hash}` : "Built-in";
  const level = ref.source === "ORG" ? "Organization" : "Project";
  return ref.version == null ? level : `${level} v${ref.version}`;
}

/** A run's templates, one each: "Implement · Project v3", "Project rules · Built-in". */
export function runTemplates(run: { templates: Partial<Record<PromptKey, { source: PromptSource | "TASK"; version?: number | null; hash?: string | null }>> }): string[] {
  return Object.entries(run.templates)
    .filter((entry): entry is [string, NonNullable<(typeof entry)[1]>] => !!entry[1])
    .map(([key, ref]) => `${promptKeyTitle(key)} · ${templateRefText(ref)}`);
}

const KIND_TEXT: Record<string, string> = {
  // A round on the pull request's comments, a CI fix, a merge of the base branch, the review summary.
  REVIEW_REWORK: "rework",
  QA_REWORK: "QA rework",
  QA_HANDOVER: "QA hand-over",
};

/** What a run was: its phase, and for a session beside the phase's own work, which — "Review · rework". */
export function runLabel(run: Pick<TaskPromptRun, "phase" | "kind">): string {
  if (run.kind === "BUGFIX" || run.phase === "BugFix") return "Bug fix";
  const phase = phaseLabel(run.phase);
  if (!run.kind || run.kind === "PHASE") return phase;
  return `${phase} · ${KIND_TEXT[run.kind] ?? run.kind.toLowerCase().replace(/_/g, " ")}`;
}

/** "Nov 2, 14:02" — the year too when it is not this one. */
export function formatWhen(iso: string | null): string {
  if (!iso) return "—";
  const at = new Date(iso);
  if (Number.isNaN(at.getTime())) return iso;
  const sameYear = at.getFullYear() === new Date().getFullYear();
  return at.toLocaleString(undefined, {
    month: "short",
    day: "numeric",
    ...(sameYear ? {} : { year: "numeric" }),
    hour: "2-digit",
    minute: "2-digit",
  });
}

/** Where the text comes from, as the chip beside it says on [level]'s page. */
export function sourceChipText(source: PromptSource, level: "PROJECT" | "ORG"): string {
  if (source === "BUILTIN") return "Built-in";
  if (source === "PROJECT") return "Project";
  return level === "ORG" ? "Organization" : "From organization";
}

/**
 * A placeholder as the server reads one: a name of letters, digits and underscores in double braces, spaces allowed inside
 * them. Anything else in braces — `${{ secrets.X }}`, `{{ .Values.image }}` — is plain text.
 */
const TOKEN = /\{\{\s*([A-Za-z_][A-Za-z0-9_]*)\s*\}\}/g;

/** A `{{…}}` in the text that the server refuses: what was written, and the placeholder meant, where one is. */
export interface StrayPlaceholder {
  written: string;
  /** `{{NAME}}` of the prompt's placeholder it looks like — written with spaces, or in another case; null when none. */
  suggestion: string | null;
}

/**
 * How [text] uses the template's placeholders: each one's count — written exactly `{{NAME}}` — and every other name-like
 * `{{…}}`, which the server refuses: not one of this prompt's, or one of them written another way. Only a hint as the
 * person types: the server's own check decides.
 */
export function placeholderUse(text: string, placeholders: PromptPlaceholder[]): { counts: Map<string, number>; stray: StrayPlaceholder[] } {
  const counts = new Map(placeholders.map((p) => [p.name, 0]));
  const stray = new Map<string, StrayPlaceholder>();
  for (const match of text.matchAll(TOKEN)) {
    const [written, name] = match;
    const count = counts.get(name);
    if (count !== undefined && written === `{{${name}}}`) {
      counts.set(name, count + 1);
      continue;
    }
    const meant = placeholders.find((p) => p.name === name) ?? placeholders.find((p) => p.name === name.toUpperCase());
    if (!stray.has(written)) stray.set(written, { written, suggestion: meant ? `{{${meant.name}}}` : null });
  }
  return { counts, stray: [...stray.values()] };
}
