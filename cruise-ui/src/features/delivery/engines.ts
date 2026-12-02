/**
 * The AI engines' ids, as the server names them: what `/api/delivery/engines` lists, a phase runs on and a setting stores.
 * Code compares an engine with these, never with the id spelled out.
 */
export const ENGINE = { claude: "anthropic", codex: "openai", gemini: "google" } as const;

/** The id of one of the engines. */
export type EngineId = (typeof ENGINE)[keyof typeof ENGINE];
