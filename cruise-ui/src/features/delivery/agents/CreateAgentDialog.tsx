import { useState } from "react";
import { useMutation } from "@tanstack/react-query";
import { X } from "lucide-react";
import { deliveryApi } from "../api";
import type { AgentInfo, AgentPermissions } from "../api";
import { phaseLabel } from "../phaseLabels";
import { cn } from "@/shared/ui/utils";
import { errorText } from "./errorText";

/**
 * New agent: its name, who is responsible for it — a manager names anyone, anybody else is responsible for their own — and
 * the phases it serves, of the ones [perms] allow. [onCreated] gets the agent and its token, which is shown once.
 */
export function CreateAgentDialog({
  perms,
  onClose,
  onCreated,
}: {
  perms: AgentPermissions;
  onClose: () => void;
  onCreated: (res: { agent: AgentInfo; token: string }) => void;
}) {
  const [name, setName] = useState("");
  // A non-manager always owns what they register; the server ignores anything else they might send.
  const [ownerEmail, setOwnerEmail] = useState(perms.isAdmin ? "" : (perms.myEmail ?? ""));
  const [phases, setPhases] = useState<string[]>([]);

  const create = useMutation({
    mutationFn: () => deliveryApi.createAgent({ name: name.trim(), ownerEmail: ownerEmail.trim(), phases }),
    onSuccess: onCreated,
  });

  const togglePhase = (phase: string) =>
    setPhases((prev) => (prev.includes(phase) ? prev.filter((p) => p !== phase) : [...prev, phase]));

  const valid = name.trim() !== "" && ownerEmail.trim() !== "" && phases.length > 0;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center">
      <div className="absolute inset-0 bg-black/40 dark:bg-black/70" onClick={onClose} />
      <div className="relative w-full max-w-md rounded-lg bg-surface p-6 shadow-xl">
        <div className="flex items-center justify-between">
          <h3 className="text-base font-semibold text-gray-900">New agent</h3>
          <button type="button" onClick={onClose} className="text-gray-400 hover:text-gray-600">
            <X className="h-4 w-4" />
          </button>
        </div>

        <label className="mt-4 block text-xs font-medium text-gray-500">Name</label>
        <input
          value={name}
          onChange={(e) => setName(e.target.value)}
          placeholder="implement-bot-1"
          className="mt-1 w-full rounded-md border border-gray-300 px-3 py-1.5 text-sm focus:border-blue-500 focus:outline-none"
        />

        <label className="mt-3 block text-xs font-medium text-gray-500">Responsible (email)</label>
        <input
          value={ownerEmail}
          onChange={(e) => setOwnerEmail(e.target.value)}
          disabled={!perms.isAdmin}
          placeholder="kate@example.com"
          className="mt-1 w-full rounded-md border border-gray-300 px-3 py-1.5 text-sm focus:border-blue-500 focus:outline-none disabled:bg-gray-50 disabled:text-gray-500"
        />
        {!perms.isAdmin && (
          <p className="mt-1 text-[11px] text-gray-400">
            An agent you register is yours — only a manager can register one for somebody else.
          </p>
        )}

        <label className="mt-3 block text-xs font-medium text-gray-500">Phases this agent serves</label>
        <div className="mt-1 flex flex-wrap gap-1.5">
          {perms.allowedPhases.map((phase) => (
            <button
              key={phase}
              type="button"
              onClick={() => togglePhase(phase)}
              className={cn(
                "rounded-md border px-2 py-1 text-xs font-medium",
                phases.includes(phase)
                  ? "border-blue-600 bg-blue-50 text-blue-700"
                  : "border-gray-200 text-gray-500 hover:bg-gray-50",
              )}
            >
              {phaseLabel(phase)}
            </button>
          ))}
        </div>

        {phases.some((p) => ["RESEARCH", "DESIGN", "PLAN"].includes(p)) && (
          <p className="mt-2 text-[11px] text-amber-700">
            An analysis agent returns the phase document as text and never writes to a repository — the
            portal commits it. Read the Analyst agent brief before handing the token over.
          </p>
        )}

        {phases.some((p) => ["PREPARATION", "TESTING", "TEST_RESULT"].includes(p)) && (
          <p className="mt-2 text-[11px] text-amber-700">
            QA work is pulled, not dispatched: an agent registered for a QA phase polls the QA queue and is
            offered tasks sitting in the phases it serves. It deploys on Preparation and reports on each phase.
          </p>
        )}

        {create.isError && <div className="mt-3 text-xs text-red-700">{errorText(create.error)}</div>}

        <div className="mt-5 flex justify-end gap-2">
          <button
            type="button"
            onClick={onClose}
            className="rounded-lg border border-gray-200 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-50"
          >
            Cancel
          </button>
          <button
            type="button"
            onClick={() => create.mutate()}
            disabled={!valid || create.isPending}
            className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
          >
            {create.isPending ? "Creating…" : "Create"}
          </button>
        </div>
      </div>
    </div>
  );
}
