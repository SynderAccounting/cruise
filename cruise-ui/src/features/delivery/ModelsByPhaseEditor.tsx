import { useMemo, useState } from "react";
import { ENGINE, type EngineId } from "./engines";
import { useEngines } from "./hooks";
import { phaseLabel } from "./phaseLabels";
import { useQaAvailable } from "@/features/organization/hooks";

/** The rows, by the keys the setting holds them under. */
const PHASES = ["Default", "RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "BugFix"] as const;

/** The session only an organization with QA runs: a fix of a bug QA found. Without QA its row is not offered; a saved one stays. */
const QA_ONLY = "BugFix";

/** The two rows that are no phase of a task, as people read them; a phase is named as everywhere else ([phaseLabel]). */
const OWN_NAMES: Record<string, string> = { Default: "Default", BugFix: "Bug fix" };

/** How a row is named: one style for all — "Default", "Research", …, "Bug fix" — whatever its key in the setting is. */
function rowName(phase: string): string {
  return OWN_NAMES[phase] ?? phaseLabel(phase);
}

/** The engine Default runs on while it names none (the server's `EngineSelector`): Claude. */
const DEFAULT_ENGINE: EngineId = ENGINE.claude;

/** The model list's choice of a name it does not hold: the name is typed beside it. No model is named like this. */
const OTHER = "::other::";

type Entry = { provider: string; model: string };
type Config = Record<string, Entry>;

function parse(json: string): Config {
  try {
    const obj = JSON.parse(json || "{}") as Record<string, unknown>;
    const out: Config = {};
    for (const [k, v] of Object.entries(obj)) {
      if (v && typeof v === "object") {
        const o = v as Record<string, unknown>;
        out[k] = { provider: String(o.provider ?? ""), model: String(o.model ?? "") };
      }
    }
    return out;
  } catch {
    return {};
  }
}

/**
 * Matrix editor for `delivery.models-by-phase`: phase → { provider, model }, three named columns — the phase, its AI
 * engine, the engine's model: the engine is picked first, and the model list is that engine's.
 *
 * Default always runs on an engine — Claude while it names none — so its row shows that engine and takes a model at once.
 * Any other phase either follows Default, engine and model together, or names an engine of its own and then a model.
 *
 * The model is a list, always whole: the engine's own default, every name the platform offers for the engine, and
 * *Other name…*, which takes any other in a field beside it. It used to be a text field with suggestions, and a browser
 * narrows suggestions to what the field already holds — so a row with a model saved offered that one name and nothing
 * else until its engine was picked again, which emptied the field.
 */
export function ModelsByPhaseEditor({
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
  const qa = useQaAvailable();
  /** The rows whose model is being typed: *Other name…* was picked there, and the field may still be empty. */
  const [typing, setTyping] = useState<Record<string, boolean>>({});

  const setEntry = (phase: string, next: Entry) => {
    const out = { ...cfg };
    // Nothing is stored for a phase that follows Default, nor for a Default on Claude with no model: that is what an
    // empty setting means already.
    const nothing = phase === "Default" ? next.provider === DEFAULT_ENGINE && next.model === "" : next.provider === "";
    if (nothing) delete out[phase];
    else out[phase] = next;
    onChange(JSON.stringify(out));
  };

  return (
    <div className="space-y-2">
      <p className="text-xs text-gray-500">
        Pick a phase&apos;s AI engine, then the engine&apos;s model. <span className="font-medium">Default</span> runs Claude until
        another engine is picked; a phase left on <span className="font-medium">As Default</span> runs Default&apos;s engine and
        model. <span className="font-medium">Engine&apos;s default</span> leaves the model to the engine itself. The models listed
        are the platform&apos;s for the engine; <span className="font-medium">Other name…</span> takes any other.
      </p>
      <div role="table" aria-label="Model per phase" className="space-y-3 sm:space-y-1.5">
        <div role="row" className="hidden grid-cols-[7rem_11rem_minmax(0,1fr)] gap-2 text-xs font-medium text-gray-500 sm:grid">
          <span role="columnheader">Phase</span>
          <span role="columnheader">AI engine</span>
          <span role="columnheader">Model</span>
        </div>
        {PHASES.filter((phase) => qa || phase !== QA_ONLY).map((phase) => {
          const entry = cfg[phase] ?? { provider: "", model: "" };
          const isDefault = phase === "Default";
          const provider = isDefault ? entry.provider || DEFAULT_ENGINE : entry.provider;
          const engine = engines.find((e) => e.id === provider);
          const inherits = !isDefault && provider === "";
          const name = rowName(phase);
          const offered = engine?.models ?? [];
          // A saved name the engine's list does not hold is one that was typed: it shows in the field, not as a made-up
          // entry of the list. While the engines are not here yet it stays in the list, so nothing jumps when they come.
          const typed = !inherits && (typing[phase] === true || (!!engine && entry.model !== "" && !offered.includes(entry.model)));
          return (
            <div key={phase} role="row" className="grid grid-cols-2 items-start gap-x-2 gap-y-1 sm:grid-cols-[7rem_11rem_minmax(0,1fr)]">
              <span role="rowheader" className="col-span-2 text-sm font-medium text-gray-700 sm:col-span-1 sm:pt-2">
                {name}
              </span>
              <div role="cell" className="min-w-0">
                <span className="mb-0.5 block text-[11px] text-gray-500 sm:hidden">AI engine</span>
                <select
                  className="input w-full"
                  aria-label={`${name}: AI engine`}
                  disabled={disabled}
                  value={provider}
                  onChange={(e) => {
                    setTyping((rows) => ({ ...rows, [phase]: false }));
                    setEntry(phase, { provider: e.target.value, model: "" });
                  }}
                >
                  {!isDefault && <option value="">As Default</option>}
                  {/* A saved engine the list does not hold — or the list not here yet — stays visible, so saving changes nothing unasked. */}
                  {provider !== "" && !engine && <option value={provider}>{provider === DEFAULT_ENGINE ? "Claude" : provider}</option>}
                  {engines.map((e) => (
                    <option key={e.id} value={e.id}>
                      {e.displayName}
                    </option>
                  ))}
                </select>
              </div>
              {/* A name being typed has the row's whole width under the list: the panel this opens in is narrow. */}
              <div role="cell" className="flex min-w-0 flex-col gap-1">
                <div className="min-w-0">
                  <span className="mb-0.5 block text-[11px] text-gray-500 sm:hidden">Model</span>
                  <select
                    className="input w-full"
                    aria-label={`${name}: model`}
                    disabled={disabled || inherits}
                    value={inherits ? "" : typed ? OTHER : entry.model}
                    onChange={(e) => {
                      const picked = e.target.value;
                      setTyping((rows) => ({ ...rows, [phase]: picked === OTHER }));
                      // *Other name…* keeps what is there to be edited; a name of the list, or none, replaces it.
                      if (picked !== OTHER) setEntry(phase, { provider, model: picked });
                    }}
                  >
                    <option value="">{inherits ? "As Default" : "Engine's default"}</option>
                    {!inherits && !engine && entry.model !== "" && <option value={entry.model}>{entry.model}</option>}
                    {!inherits && offered.map((m) => (
                      <option key={m} value={m}>
                        {m}
                      </option>
                    ))}
                    {!inherits && <option value={OTHER}>Other name…</option>}
                  </select>
                </div>
                {typed && (
                  <input
                    className="input w-full min-w-0"
                    aria-label={`${name}: model name`}
                    disabled={disabled}
                    value={entry.model}
                    placeholder="The model's name"
                    autoFocus={typing[phase] === true}
                    onChange={(ev) => {
                      // The field stays while its name is being rewritten, emptied on the way included.
                      setTyping((rows) => ({ ...rows, [phase]: true }));
                      setEntry(phase, { provider, model: ev.target.value });
                    }}
                  />
                )}
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
}
