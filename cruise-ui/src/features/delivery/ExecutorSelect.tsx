import { useLocalSessions } from "@/features/organization/hooks";
import { useAgentsForAssignment } from "./hooks";

/**
 * The stored value the way the server reads it: `local` and `external` in any case, `external:<agent>` trimmed. An
 * empty value takes the organization's default — Local for one with local sessions, External for one without
 * (`useLocalSessions`).
 */
function normalise(raw: string, localByDefault: boolean): string {
  const value = raw.trim();
  const lower = value.toLowerCase();
  if (value === "") return localByDefault ? "local" : "external";
  if (lower === "local") return "local";
  if (lower === "external") return "external";
  if (lower.startsWith("external:")) {
    const name = value.slice("external:".length).trim();
    return name ? `external:${name}` : "external";
  }
  return value;
}

/**
 * Who runs a family of phases for every task whose card does not choose — the global `delivery.implement-executor`
 * and `delivery.analyst-executor`. The same choices as a task's own executor picker; a free-text field let a typo
 * through, and the server read anything it did not recognise as Local without a word.
 *
 * A stored value that is not on the list stays visible as its own option, saying what the server does with it, so it
 * can be seen and replaced rather than silently shown as something else.
 */
export function ExecutorSelect({
  value,
  onChange,
  phases,
  disabled = false,
}: {
  value: string;
  onChange: (next: string) => void;
  /** Every phase an agent must serve to be offered — a family moves together. */
  phases: string[];
  disabled?: boolean;
}) {
  const { data: agents = [], isSuccess } = useAgentsForAssignment(true);
  const { available: localAvailable } = useLocalSessions();
  const eligible = agents.filter((a) => a.status === "ACTIVE" && phases.every((p) => a.phases.includes(p)));
  const current = normalise(value, localAvailable);
  const listed = current === "local" || current === "external" || eligible.some((a) => `external:${a.name}` === current);
  const unlistedLabel = current.startsWith("external:")
    ? isSuccess
      ? `${current.slice("external:".length)} — not active or not enabled for all of these phases; any agent takes the work`
      : current.slice("external:".length)
    : `"${current}" — not a choice; runs as ${localAvailable ? "Local" : "External"}`;

  return (
    <select className="input" value={current} onChange={(e) => onChange(e.target.value)} disabled={disabled}>
      <option value="local">Local (this server)</option>
      <option value="external">Any external agent</option>
      {/* Named with its owner: the work runs on that person's machine, and its pull request comes from their
          GitHub account. */}
      {eligible.map((a) => (
        <option key={a.id} value={`external:${a.name}`}>{`${a.name} — ${a.ownerEmail}`}</option>
      ))}
      {!listed && <option value={current}>{unlistedLabel}</option>}
    </select>
  );
}
