import type { TaskPhaseEngine, TaskPromptEntry, TaskPromptUse, TaskSettings, TaskSnapshotVersion } from "../api/types.js";

/** The key of the engine/model setting a task keeps. */
const MODELS_BY_PHASE = "delivery.models-by-phase";

/** How many versions the history lists unless asked for all. */
export const HISTORY_LIMIT = 5;

/** The words of a phase or prompt key, the portal's own: "TEST_RESULT" is "Test result", the bug fix's session is "Bug fix". */
function phaseLabel(phase: string): string {
  if (phase === "BugFix") return "Bug fix";
  if (phase === "PROJECT_RULES") return "Project rules";
  return phase
    .split("_")
    .map((word, i) => (i === 0 ? word.charAt(0) + word.slice(1).toLowerCase() : word.toLowerCase()))
    .join(" ");
}

/** A kept key as people read it: "AI engine and model", "Implement prompt", "Project rules prompt". */
export function keyName(key: string): string {
  return key === MODELS_BY_PHASE ? "AI engine and model" : `${phaseLabel(key)} prompt`;
}

/** The portal's engines by id, named as its pages name them. */
const ENGINE_NAMES: Record<string, string> = { anthropic: "Claude", openai: "Codex", google: "Gemini" };

/** An engine as people read it: "anthropic" is "Claude"; an engine this CLI does not know, its id with a capital. */
function engineName(id: string): string {
  return ENGINE_NAMES[id] ?? id.charAt(0).toUpperCase() + id.slice(1);
}

const PROMPT_KEYS = new Set(["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PROJECT_RULES"]);

/** A key a task keeps: a version taken from the project also records every other task-scoped setting that changed. */
const isKeptKey = (key: string) => key === MODELS_BY_PHASE || PROMPT_KEYS.has(key);

/** "Claude · opus": the engine, then the model asked for, else the one the CLI reported, else "default". */
function engineModelText(engine: string, model: string | null | undefined, reported: string | null | undefined): string {
  return `${engineName(engine)} · ${model || reported || "default"}`;
}

/** A person from an email: its local part; "Cruise" when nobody started it. */
function nameFromEmail(email: string | null): string {
  if (!email) return "Cruise";
  const at = email.indexOf("@");
  return at > 0 ? email.slice(0, at) : email;
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** "Nov 20 14:31" in UTC; "" for a missing or unreadable value. */
function when(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "";
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${MONTHS[date.getUTCMonth()]} ${date.getUTCDate()} ${pad(date.getUTCHours())}:${pad(date.getUTCMinutes())}`;
}

/** The models-by-phase value as an object: `{phase: {provider, model}}`; none stored, or not such an object, is "no phase set". */
type PhaseModels = Record<string, { provider?: string | null; model?: string | null }>;

function parsePhaseModels(value: string | null): PhaseModels {
  if (!value) return {};
  try {
    const parsed: unknown = JSON.parse(value);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? (parsed as PhaseModels) : {};
  } catch {
    return {};
  }
}

/** "Claude · opus", or "Default" for a phase nothing is set for. */
function phaseModelText(models: PhaseModels, phase: string): string {
  const m = models[phase] ?? models.Default;
  if (!m || (!m.provider && !m.model)) return "Default";
  return m.provider ? engineModelText(m.provider, m.model, null) : (m.model as string);
}

/** A template as people read it: "Project v5", "Organization v2", "This task v2", "Built-in" (with the text's hash on request). */
function templateText(ref: TaskPromptUse, withHash = false): string {
  if (ref.source === "TASK") return ref.version == null ? "This task's own" : `This task v${ref.version}`;
  if (ref.source === "BUILTIN") return withHash && ref.hash ? `Built-in · ${ref.hash}` : "Built-in";
  const level = ref.source === "ORG" ? "Organization" : "Project";
  return ref.version == null ? level : `${level} v${ref.version}`;
}

const refKey = (ref: TaskPromptUse) => `${ref.source}|${ref.version ?? ""}|${ref.hash ?? ""}`;

/** The project's template now is another than the task's; two built-in texts are not told apart. */
function promptDiffers(prompt: TaskPromptEntry): boolean {
  return refKey(prompt.backend) !== refKey(prompt.next) && !(prompt.backend.source === "BUILTIN" && prompt.next.source === "BUILTIN");
}

const firstRan = (phases: TaskPhaseEngine[]) => phases.find((p) => p.state === "RAN");

/** What a version records, in a sentence; `keys` adds what it changed. */
function reasonText(version: TaskSnapshotVersion, started: string | null, withKeys: boolean): string {
  const keys = withKeys ? version.changedKeys.filter(isKeptKey).map(keyName).join(", ") : "";
  const tail = keys ? `: ${keys}` : "";
  switch (version.reason) {
    case "START":
      return started ? `Taken when ${started} started` : "Taken at the start";
    case "MID_TASK":
      return "Taken mid-task";
    case "USE_PROJECT":
      return `Took the project's settings${tail}`;
    case "EDIT":
      return `Changed for this task${tail}`;
    case "PROJECT_APPLIED":
      return `The project's change applied${tail}`;
    default:
      return String(version.reason);
  }
}

/** Indented lines of columns separated by two spaces, every column but the last padded to its longest cell. */
function aligned(rows: string[][]): string[] {
  const widths = rows[0].map((_, i) => Math.max(...rows.map((row) => row[i].length)));
  return rows.map((row) => `  ${row.map((cell, i) => (i === row.length - 1 ? cell : cell.padEnd(widths[i]))).join("  ")}`.trimEnd());
}

function phaseLines(settings: TaskSettings): string[] {
  const models = settings.entries.find((entry) => entry.key === MODELS_BY_PHASE);
  const kept = models?.setForTask ? parsePhaseModels(models.next.value) : {};
  const rows = settings.phases.map((p): string[] => {
    const value =
      p.runner === "EXTERNAL" || !p.engine
        ? p.runner === "EXTERNAL"
          ? p.agent
            ? `Agent ${p.agent}`
            : "External agent"
          : "—"
        : engineModelText(p.engine, p.model, p.reportedModel);
    const own = models?.setForTask && (p.phase in kept || "Default" in kept) ? "(set for this task)" : "";
    return [phaseLabel(p.phase), value, p.state === "RAN" ? "ran" : "next", own];
  });
  return rows.length > 0 ? aligned(rows) : ["  None"];
}

function promptLines(settings: TaskSettings): string[] {
  const rows = settings.prompts.map((p): string[] => [
    keyName(p.key),
    `${templateText(p.next)}${promptDiffers(p) ? `  · project now: ${templateText(p.backend)}` : ""}${p.setForTask ? "  (set for this task)" : ""}`,
  ]);
  return rows.length > 0 ? aligned(rows) : ["  None"];
}

/** What the task keeps against the project: kept models and prompts that differ, and the ones set for this task. */
function differenceLines(settings: TaskSettings): string[] {
  const lines: string[] = [];
  const models = settings.entries.find((entry) => entry.key === MODELS_BY_PHASE);
  if (models?.kept) {
    const kept = parsePhaseModels(models.next.value);
    const now = parsePhaseModels(models.backend.value);
    const names = [...settings.phases.map((p) => p.phase), ...Object.keys(kept), ...Object.keys(now)].filter((k, i, all) => k !== "Default" && all.indexOf(k) === i);
    const own = models.setForTask ? "  (set for this task)" : "";
    const phases = names.filter((phase) => phaseModelText(kept, phase) !== phaseModelText(now, phase));
    for (const phase of phases) lines.push(`${phaseLabel(phase)}: ${phaseModelText(kept, phase)} → project now ${phaseModelText(now, phase)}${own}`);
    if (phases.length === 0 && (kept.Default || now.Default) && phaseModelText(kept, "Default") !== phaseModelText(now, "Default"))
      lines.push(`Other phases: ${phaseModelText(kept, "Default")} → project now ${phaseModelText(now, "Default")}${own}`);
    if (phases.length === 0 && lines.length === 0 && models.setForTask) lines.push(`${keyName(models.key)}: set for this task, the same as the project's now`);
  }
  for (const p of settings.prompts) {
    if (!p.kept) continue;
    if (p.setForTask || promptDiffers(p))
      lines.push(`${keyName(p.key)}: ${templateText(p.next, true)} → project now ${templateText(p.backend, true)}${p.setForTask ? "  (set for this task)" : ""}`);
  }
  return lines.length > 0 ? lines.map((line) => `  ${line}`) : ["  None"];
}

function historyLines(settings: TaskSettings, started: string | null, allVersions: boolean): string[] {
  const sorted = [...settings.versions].sort((a, b) => b.version - a.version);
  const shown = allVersions ? sorted : sorted.slice(0, HISTORY_LIMIT);
  const lines = shown.map((v, i) => {
    const parts = [reasonText(v, started, true), when(v.createdAt), nameFromEmail(v.createdBy), `${v.sessions} ${v.sessions === 1 ? "session" : "sessions"}`].filter(Boolean);
    return `  v${v.version}  ${parts.join("  ·  ")}${i === 0 ? "  (current)" : ""}`;
  });
  if (sorted.length > shown.length) lines.push(`  … ${sorted.length - shown.length} older ${sorted.length - shown.length === 1 ? "version" : "versions"}; --history shows all`);
  return lines.length > 0 ? lines : ["  None"];
}

export interface SettingsRenderOptions {
  /** List every version in the history, not the last {@link HISTORY_LIMIT}. */
  allVersions?: boolean;
}

/** The task's settings as `cruise settings` prints them: the header, the phases' engines, the prompt templates, the differences with the project and the history. */
export function renderSettings(issueKey: string, settings: TaskSettings, { allVersions = false }: SettingsRenderOptions = {}): string {
  const ran = firstRan(settings.phases);
  const started = ran ? phaseLabel(ran.phase) : null;
  const { snapshot } = settings;
  const header = snapshot
    ? [issueKey, `settings v${snapshot.version}`, reasonText(snapshot, started, false), when(snapshot.createdAt), nameFromEmail(snapshot.createdBy)].filter(Boolean).join(" · ")
    : `${issueKey} · Takes the project's settings when it starts`;
  const sections: string[][] = [
    [header],
    ["AI engine and model per phase", ...phaseLines(settings)],
    ["Prompt templates", ...promptLines(settings)],
    ["Differences from the project", ...differenceLines(settings)],
  ];
  if (settings.versions.length > 0) sections.push(["History", ...historyLines(settings, started, allVersions)]);
  return sections.map((lines) => lines.join("\n")).join("\n\n");
}
