import { useMemo, useState } from "react";
import { Plus, X } from "lucide-react";
import { useJiraIssueTypes } from "./hooks";
import { useQaAvailable } from "@/features/organization/hooks";
import { cn } from "@/shared/ui/utils";

const PHASES = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT"] as const;
type Phase = (typeof PHASES)[number];
const FULL: Phase[] = [...PHASES];
/** The QA group: an organization without QA gets none of them on any task, so none is offered here. */
const QA: Phase[] = ["PREPARATION", "TESTING", "TEST_RESULT"];

type Config = Record<string, string[]>; // type -> phase names (canonical order)

function parse(json: string): Config {
  try {
    const obj = JSON.parse(json || "{}") as Record<string, unknown>;
    const out: Config = {};
    for (const [k, v] of Object.entries(obj)) if (Array.isArray(v)) out[k] = v.map(String);
    if (!out.Default) out.Default = [...FULL];
    return out;
  } catch {
    return { Default: [...FULL] };
  }
}

// Always-canonical order. No phase is mandatory — a type may run e.g. RESEARCH only.
function normalize(phases: string[]): Phase[] {
  const set = new Set(phases.map((p) => p.toUpperCase()).filter((p): p is Phase => (PHASES as readonly string[]).includes(p)));
  return FULL.filter((p) => set.has(p));
}

export function PhasesByIssueTypeEditor({
  value,
  onChange,
  disabled,
}: {
  value: string;
  onChange: (json: string) => void;
  disabled?: boolean;
}) {
  const { data: issueTypes = [] } = useJiraIssueTypes();
  const qa = useQaAvailable();
  const cfg = useMemo(() => parse(value), [value]);
  const [adding, setAdding] = useState("");

  const rows = ["Default", ...Object.keys(cfg).filter((k) => k !== "Default")];
  const write = (next: Config) => onChange(JSON.stringify(next));

  const toggle = (type: string, phase: Phase) => {
    const cur = new Set(normalize(cfg[type] ?? FULL));
    if (cur.has(phase)) cur.delete(phase);
    else cur.add(phase);
    write({ ...cfg, [type]: FULL.filter((p) => cur.has(p)) });
  };
  const removeRow = (type: string) => {
    const next = { ...cfg };
    delete next[type];
    write(next);
  };
  const addRow = (type: string) => {
    if (!type || cfg[type]) return;
    write({ ...cfg, [type]: [...FULL] });
    setAdding("");
  };

  const available = issueTypes.filter((t) => !rows.includes(t));

  return (
    <div className="space-y-2">
      {rows.map((type) => {
        const phases = new Set(normalize(cfg[type] ?? FULL));
        return (
          <div key={type} className="flex items-center gap-2">
            <span className="w-28 shrink-0 truncate text-sm font-medium text-gray-700">{type}</span>
            <div className="flex flex-wrap gap-1.5">
              {PHASES.filter((p) => qa || !QA.includes(p)).map((p) => {
                const on = phases.has(p);
                return (
                  <button
                    key={p}
                    type="button"
                    disabled={disabled}
                    onClick={() => toggle(type, p)}
                    className={cn(
                      "rounded px-2 py-0.5 text-xs",
                      on ? "bg-blue-600 text-white" : "bg-gray-100 text-gray-500",
                    )}
                  >
                    {p}
                  </button>
                );
              })}
            </div>
            {type !== "Default" && !disabled && (
              <button type="button" onClick={() => removeRow(type)} className="text-gray-400 hover:text-red-500" aria-label="Remove">
                <X className="h-4 w-4" />
              </button>
            )}
          </div>
        );
      })}
      {!disabled && (
        <div className="flex items-center gap-2 pt-1">
          {issueTypes.length > 0 ? (
            <select className="input w-48" value={adding} onChange={(e) => addRow(e.target.value)}>
              <option value="">+ Add issue type…</option>
              {available.map((t) => (
                <option key={t} value={t}>{t}</option>
              ))}
            </select>
          ) : (
            <div className="flex items-center gap-1.5">
              <input
                className="input w-48"
                placeholder="Issue type name"
                value={adding}
                onChange={(e) => setAdding(e.target.value)}
                onKeyDown={(e) => {
                  // Enter adds the type; inside a settings row it would otherwise submit the row's form.
                  if (e.key === "Enter") {
                    e.preventDefault();
                    addRow(adding.trim());
                  }
                }}
              />
              <button type="button" className="text-gray-500 hover:text-blue-700" onClick={() => addRow(adding.trim())} aria-label="Add">
                <Plus className="h-4 w-4" />
              </button>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
