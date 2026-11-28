import { useState, type KeyboardEvent } from "react";
import { Plus, X } from "lucide-react";
import { parseJson } from "./values";

/**
 * `delivery.claude-models`, `delivery.codex-models` and `delivery.gemini-models` (Platform settings → Execution & paths):
 * the model names Model per phase offers for one engine, in this order. Stored as a JSON array of names.
 *
 * A name is typed — or several pasted, apart by commas, spaces or lines — and added with Enter or Add; × takes one off.
 * Nothing checks a name against its vendor: the list is what people are offered, and the field there still takes any
 * other name.
 */
export function ModelNamesEditor({ value, onChange, id }: { value: string; onChange: (value: string) => void; id: string }) {
  const parsed = parseJson(value);
  const names = Array.isArray(parsed) ? parsed.map(String) : [];
  const [typed, setTyped] = useState("");
  const [note, setNote] = useState<string | null>(null);

  const add = () => {
    const wanted = typed.split(/[\s,]+/).filter(Boolean);
    if (wanted.length === 0) return;
    const fresh = wanted.filter((name, at) => !names.includes(name) && wanted.indexOf(name) === at);
    const listed = wanted.filter((name) => names.includes(name));
    // A name that is there already is not added twice, and the line says which.
    setNote(listed.length > 0 ? `Already in the list: ${[...new Set(listed)].join(", ")}` : null);
    if (fresh.length > 0) onChange(JSON.stringify([...names, ...fresh]));
    setTyped("");
  };

  // Enter adds the name; it must not apply the whole panel.
  const onKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.key !== "Enter") return;
    event.preventDefault();
    add();
  };

  return (
    <div className="space-y-3">
      {names.length === 0 ? (
        <p className="text-sm text-gray-500">No name is offered. Model per phase still takes any name typed there.</p>
      ) : (
        <ul className="space-y-1.5">
          {names.map((name) => (
            <li key={name} className="flex items-center gap-2 rounded-md border border-gray-200 py-1 pl-3 pr-1">
              <span className="min-w-0 flex-1 break-all font-mono text-sm text-gray-900">{name}</span>
              <button
                type="button"
                aria-label={`Remove ${name}`}
                onClick={() => {
                  setNote(null);
                  onChange(JSON.stringify(names.filter((other) => other !== name)));
                }}
                className="grid h-9 w-9 shrink-0 place-items-center rounded-md text-gray-500 hover:bg-gray-100 hover:text-gray-900"
              >
                <X className="h-4 w-4" aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
      )}
      <div className="flex items-center gap-2">
        <input
          id={id}
          type="text"
          value={typed}
          onChange={(event) => setTyped(event.target.value)}
          onKeyDown={onKeyDown}
          placeholder="A model name, as its CLI takes it"
          autoComplete="off"
          spellCheck={false}
          className="input min-w-0 flex-1 font-mono text-sm"
        />
        <button
          type="button"
          onClick={add}
          disabled={typed.trim() === ""}
          className="inline-flex h-9 shrink-0 items-center gap-1.5 rounded-lg border border-gray-300 bg-surface px-3 text-sm font-medium text-gray-800 hover:bg-gray-50 disabled:opacity-50"
        >
          <Plus className="h-4 w-4" aria-hidden="true" />
          Add
        </button>
      </div>
      {note && (
        <p role="status" className="text-xs text-amber-800 dark:text-amber-300">
          {note}
        </p>
      )}
    </div>
  );
}
