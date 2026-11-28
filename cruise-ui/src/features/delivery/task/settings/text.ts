import { promptKeyTitle } from "@/features/prompts/text";
import type { EngineInfo } from "../../api";

/** An engine as people read it: its display name, or its id when the platform does not list it. */
export function engineName(id: string, engines: EngineInfo[]): string {
  return engines.find((e) => e.id === id)?.displayName ?? id;
}

/** "Claude · opus": the engine, then the model asked for, else the one the CLI reported, else "default". */
export function engineModelText(engine: string, model: string | null | undefined, reported: string | null | undefined, engines: EngineInfo[]): string {
  return `${engineName(engine, engines)} · ${model || reported || "default"}`;
}

/** A person from an email: its local part; "Cruise" when nobody started it (autopilot, queue, Jira auto-start). */
export function nameFromEmail(email: string | null): string {
  if (!email) return "Cruise";
  const at = email.indexOf("@");
  return at > 0 ? email.slice(0, at) : email;
}

/** The phase names a models-by-phase value holds, with the engine and model each asks for: `{phase: {provider, model}}`. */
export type PhaseModels = Record<string, { provider?: string | null; model?: string | null }>;

/** A models-by-phase value as an object; none stored, or text that is not such an object, is "no phase set". */
export function parsePhaseModels(value: string | null): PhaseModels {
  if (!value) return {};
  try {
    const parsed: unknown = JSON.parse(value);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? (parsed as PhaseModels) : {};
  } catch {
    return {};
  }
}

/** The key of the engine/model setting a task keeps. */
export const MODELS_BY_PHASE = "delivery.models-by-phase";

/** A kept key as people read it: "AI engine and model", "Implement prompt", "Project rules prompt". */
export function keyName(key: string): string {
  return key === MODELS_BY_PHASE ? "AI engine and model" : `${promptKeyTitle(key)} prompt`;
}

const PROMPT_KEYS = new Set(["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PROJECT_RULES"]);

/**
 * Whether [key] is one a task keeps — the engine/model setting or a prompt key. A version taken from the project records
 * every task-scoped setting that changed, but the tab shows only what a task keeps.
 */
export const isKeptKey = (key: string) => key === MODELS_BY_PHASE || PROMPT_KEYS.has(key);
