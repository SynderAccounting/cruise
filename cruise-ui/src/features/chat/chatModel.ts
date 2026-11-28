import type { ChatModels } from "./api";

/** What a new chat is started on: an engine, and one of its models — null for the one the CLI takes by itself. */
export interface ChatModelChoice {
  engine: string;
  model: string | null;
}

/** An option's value: the engine and the model as one string — JSON, so that no character of a model's name can split it wrongly. */
export const encodeChoice = (choice: ChatModelChoice) => JSON.stringify([choice.engine, choice.model]);
export const decodeChoice = (value: string): ChatModelChoice => {
  const [engine, model] = JSON.parse(value) as [string, string | null];
  return { engine, model };
};

/** The choice a new chat opens with: the first engine it can start on, on the model its CLI takes by itself. */
export function firstChoice(models: ChatModels | undefined): ChatModelChoice | null {
  const engine = models?.engines[0];
  return engine ? { engine: engine.id, model: null } : null;
}

/** How a chat's engine and model read on the page: "Claude · opus", "Claude · default model". */
export function chatModelLabel(engineName: string | null | undefined, model: string | null | undefined): string | null {
  if (!engineName) return null;
  return `${engineName} · ${model ?? "default model"}`;
}
