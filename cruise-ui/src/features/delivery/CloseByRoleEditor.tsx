import { useMemo } from "react";
import type { DeliveryPhase } from "./api";
import { phaseLabels } from "./phaseLabels";
import { useQaAvailable } from "@/features/organization/hooks";
import { ROLE_LABELS, type ProjectRole } from "@/shared/roles";

/** The phases a task may be closed in: every one before Done, in order. */
const PHASES: DeliveryPhase[] = ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT"];
/** The QA group: offered only where the project has QA. */
const QA_PHASES: DeliveryPhase[] = ["PREPARATION", "TESTING", "TEST_RESULT"];

/** The project roles that may be let close a task, as the server names them (`CloseByRole.ROLES`), in its order. */
const ROLES: { role: ProjectRole; label: string }[] = (["DEVELOPER", "QA", "LEAD", "PROJECT_MANAGER", "PRODUCT_OWNER"] as const).map((role) => ({
  role,
  label: ROLE_LABELS[role],
}));

type Matrix = Record<string, DeliveryPhase[]>;

function parse(json: string): Matrix {
  try {
    const value = JSON.parse(json || "{}") as Record<string, unknown>;
    const out: Matrix = {};
    for (const { role } of ROLES) {
      const phases = value[role];
      if (Array.isArray(phases)) out[role] = PHASES.filter((p) => phases.map(String).includes(p));
    }
    return out;
  } catch {
    return {};
  }
}

/** Stored as the server keeps it: roles in their order, each with its phases in order; a role with none is left out. */
function write(matrix: Matrix): string {
  const out: Matrix = {};
  for (const { role } of ROLES) if ((matrix[role] ?? []).length > 0) out[role] = PHASES.filter((p) => matrix[role].includes(p));
  return JSON.stringify(out);
}

/** Developers until QA, QA in its phases, the Lead and the Project Manager in every one, the Product Owner before Review. */
const DEFAULTS: Matrix = {
  DEVELOPER: PHASES.filter((p) => !QA_PHASES.includes(p)),
  QA: [...QA_PHASES],
  LEAD: [...PHASES],
  PROJECT_MANAGER: [...PHASES],
  PRODUCT_OWNER: ["RESEARCH", "DESIGN", "PLAN", "IMPLEMENT"],
};

/**
 * Who may close a task as done, at which phase (`delivery.close-by-role`): roles as rows, phases as columns, a checkbox
 * each. The organization's manager always may, so has no row. Nobody else may until a box is ticked — Fill with defaults
 * ticks the usual ones.
 */
export function CloseByRoleEditor({ value, onChange, disabled }: { value: string; onChange: (json: string) => void; disabled?: boolean }) {
  const qa = useQaAvailable();
  const matrix = useMemo(() => parse(value), [value]);
  const phases = PHASES.filter((p) => qa || !QA_PHASES.includes(p));

  const toggle = (role: string, phase: DeliveryPhase) => {
    const current = matrix[role] ?? [];
    const next = current.includes(phase) ? current.filter((p) => p !== phase) : [...current, phase];
    onChange(write({ ...matrix, [role]: next }));
  };

  return (
    <div className="space-y-2">
      <div className="overflow-x-auto rounded-lg border border-border">
        <table className="w-full min-w-[560px] border-collapse text-sm">
          <thead>
            <tr className="bg-sunken text-left text-xs text-muted">
              <th scope="col" className="px-3 py-2 font-medium">
                Role
              </th>
              {phases.map((p) => (
                <th key={p} scope="col" className="px-2 py-2 text-center font-medium">
                  {phaseLabels[p]}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {ROLES.map(({ role, label }) => (
              <tr key={role} className="border-t border-border-soft">
                <th scope="row" className="whitespace-nowrap px-3 py-2 text-left font-medium text-fg-2">
                  {label}
                </th>
                {phases.map((p) => (
                  <td key={p} className="px-2 py-2 text-center">
                    <input
                      type="checkbox"
                      aria-label={`${label} may close a task at ${phaseLabels[p]}`}
                      checked={(matrix[role] ?? []).includes(p)}
                      disabled={disabled}
                      onChange={() => toggle(role, p)}
                      className="h-4 w-4 rounded border-gray-300 text-blue-700 focus:ring-blue-500"
                    />
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="flex flex-wrap items-center gap-3">
        {!disabled && (
          <button type="button" onClick={() => onChange(write(DEFAULTS))} className="text-sm font-medium text-link hover:underline">
            Fill with defaults
          </button>
        )}
        <span className="text-xs text-muted">The organization&apos;s manager always may.</span>
      </div>
    </div>
  );
}
