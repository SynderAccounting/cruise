import { useMemo } from "react";
import { ENGINE } from "./engines";
import { useEngines } from "./hooks";

type Config = Record<string, { method: string }>;

function parse(json: string): Config {
  try {
    const obj = JSON.parse(json || "{}") as Record<string, unknown>;
    const out: Config = {};
    for (const [k, v] of Object.entries(obj)) {
      if (v && typeof v === "object") out[k] = { method: String((v as Record<string, unknown>).method ?? "") };
    }
    return out;
  } catch {
    return {};
  }
}

/**
 * The method a stored value names, as this editor's choices spell it: the server reads it in any case (`apikey`, as
 * the default every organization is given, is `apiKey`); anything else is none.
 */
function methodOf(stored: string | undefined): "apiKey" | "subscription" | undefined {
  const method = stored?.trim().toLowerCase();
  if (method === "apikey" || method === "api_key") return "apiKey";
  if (method === "subscription") return "subscription";
  return undefined;
}

/** The method an engine runs by when the value names none: its own default — Claude's subscription, the others' API keys. */
function defaultOf(engine: { id: string; defaultAuth?: string; supportedAuth: string[] }): "apiKey" | "subscription" {
  if (engine.defaultAuth) return engine.defaultAuth === "API_KEY" ? "apiKey" : "subscription";
  // A server that does not say: Claude runs by its subscription unless a project chose the key, as the server reads it.
  if (engine.id === ENGINE.claude) return "subscription";
  return engine.supportedAuth.includes("API_KEY") ? "apiKey" : "subscription";
}

/** Where an engine's API key is set: every engine's on one page. */
const KEY_PLACE = "Organization settings → Connections → AI Engine API";

/**
 * Per-provider auth method for `delivery.engine-auth`: { providerId: { method: "apiKey" | "subscription" } }. Claude runs by
 * its subscription's token or, by an Anthropic API key — one of them, the subscription unless this says the
 * key. Codex and Gemini by subscription use a login kept on the server, which only an organization the platform allows may
 * choose: elsewhere the option is shown disabled, and the server refuses it.
 */
export function EngineAuthEditor({
  value,
  onChange,
  disabled,
}: {
  value: string;
  onChange: (json: string) => void;
  disabled?: boolean;
}) {
  const { data: engines = [] } = useEngines();
  const cfg = useMemo(() => parse(value), [value]);

  const setMethod = (provider: string, method: string) => {
    onChange(JSON.stringify({ ...cfg, [provider]: { method } }));
  };

  return (
    <div className="space-y-2">
      {engines.map((e) => {
        const multi = e.supportedAuth.length > 1;
        const current = methodOf(cfg[e.id]?.method) ?? defaultOf(e);
        const claude = e.id === ENGINE.claude;
        const subscriptionAllowed = e.subscriptionAllowed !== false;
        return (
          <div key={e.id} className="flex flex-wrap items-center gap-2">
            <span className="w-24 shrink-0 text-sm font-medium text-gray-700">{e.displayName}</span>
            {multi ? (
              <select
                className="input w-64"
                disabled={disabled}
                value={current}
                aria-label={`${e.displayName} auth method`}
                aria-describedby={!subscriptionAllowed ? `engine-auth-${e.id}-reason` : undefined}
                onChange={(ev) => setMethod(e.id, ev.target.value)}
              >
                <option value="apiKey">API key</option>
                <option value="subscription" disabled={!subscriptionAllowed && current !== "subscription"}>
                  {claude ? "Subscription (the organization's token)" : "Subscription (CLI already logged in)"}
                </option>
              </select>
            ) : (
              <span className="text-xs text-gray-500">Subscription (OAuth token) — fixed</span>
            )}
            {multi && current === "apiKey" && <span className="text-xs text-gray-400">its key: {KEY_PLACE}</span>}
            {multi && !subscriptionAllowed && (
              <span id={`engine-auth-${e.id}-reason`} className={current === "subscription" ? "text-xs text-red-700" : "text-xs text-gray-400"}>
                by subscription only in organizations the platform allows — use its API key
              </span>
            )}
          </div>
        );
      })}
    </div>
  );
}
