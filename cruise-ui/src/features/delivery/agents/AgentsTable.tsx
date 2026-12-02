import { KeyRound, Loader2, RefreshCw } from "lucide-react";
import type { AgentInfo, AgentPermissions } from "../api";
import { useEngines } from "../hooks";
import { phaseLabel } from "../phaseLabels";
import { checkedAgo } from "../task/model";
import { cn } from "@/shared/ui/utils";
import { AgentSkillsCell } from "./AgentSkillsCell";

/** Whose row this is: an owner runs the machine behind it, and a manager stands in for every owner. */
function canManage(agent: AgentInfo, perms: AgentPermissions | undefined): boolean {
  if (!perms) return false;
  return perms.isAdmin || agent.ownerEmail.toLowerCase() === (perms.myEmail ?? "").toLowerCase();
}

/**
 * The registered agents, a row each: its name and who is responsible for it, the phases it serves, whether it has the skills
 * those phases use, its status and when it was last seen, and — for its owner and a manager — Regenerate and Disable or
 * Enable. It scrolls sideways in its box where the page is narrow.
 */
export function AgentsTable({
  agents,
  loading,
  perms,
  regenerating,
  switching,
  onRegenerate,
  onToggleStatus,
}: {
  agents: AgentInfo[];
  loading: boolean;
  perms: AgentPermissions | undefined;
  regenerating: boolean;
  switching: boolean;
  onRegenerate: (agent: AgentInfo) => void;
  onToggleStatus: (agent: AgentInfo) => void;
}) {
  const { data: engines = [] } = useEngines();
  const engineName = (id: string) => engines.find((engine) => engine.id === id)?.displayName ?? id;
  return (
    <div className="relative mt-3 overflow-x-auto">
      <table className="w-full min-w-[40rem] text-sm">
        <thead>
          <tr className="border-b border-gray-100 text-left text-xs font-medium text-gray-400">
            <th className="py-1.5 pr-3 font-medium">Agent</th>
            <th className="py-1.5 pr-3 font-medium">Phases</th>
            <th className="py-1.5 pr-3 font-medium">Skills</th>
            <th className="py-1.5 pr-3 font-medium">Status</th>
            <th className="py-1.5 text-right font-medium">Actions</th>
          </tr>
        </thead>
        <tbody className="divide-y divide-gray-100">
          {agents.map((agent) => (
            <tr key={agent.id} className="align-top">
              <td className="py-2 pr-3">
                <span className="block whitespace-nowrap font-mono text-gray-700">{agent.name}</span>
                <span className="block text-xs text-gray-500 [overflow-wrap:anywhere]" title="Responsible for the agent">
                  {agent.ownerEmail}
                </span>
              </td>
              <td className="py-2 pr-3">
                <div className="flex flex-wrap gap-1">
                  {agent.phases.map((phase) => (
                    <span key={phase} className="rounded bg-gray-100 px-1.5 py-0.5 text-[10px] font-medium text-gray-600">
                      {phaseLabel(phase)}
                    </span>
                  ))}
                </div>
              </td>
              <td className="min-w-[13rem] py-2 pr-3">
                <AgentSkillsCell skills={agent.skills} engineName={engineName} />
              </td>
              <td className="py-2 pr-3">
                <span
                  className={cn(
                    "rounded px-1.5 py-0.5 text-[10px] font-medium",
                    agent.status === "ACTIVE" ? "bg-green-100 text-green-700" : "bg-gray-100 text-gray-500",
                  )}
                >
                  {agent.status}
                </span>
                <span className="mt-1 block whitespace-nowrap text-xs text-gray-500" title={agent.lastSeenAt ? new Date(agent.lastSeenAt).toLocaleString() : undefined}>
                  {agent.lastSeenAt ? `Seen ${checkedAgo(agent.lastSeenAt)}` : "Never seen"}
                </span>
              </td>
              <td className="py-2 text-right">
                {canManage(agent, perms) ? (
                  <div className="inline-flex flex-col items-end gap-1.5">
                    <button
                      type="button"
                      onClick={() => onRegenerate(agent)}
                      disabled={regenerating}
                      title="Generate a new token (the old one stops working immediately)"
                      className="inline-flex items-center gap-1 whitespace-nowrap text-xs font-medium text-blue-700 hover:underline disabled:opacity-50"
                    >
                      <KeyRound className="h-3.5 w-3.5" /> Regenerate
                    </button>
                    <button
                      type="button"
                      onClick={() => onToggleStatus(agent)}
                      disabled={switching}
                      className="inline-flex items-center gap-1 text-xs font-medium text-gray-500 hover:underline disabled:opacity-50"
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                      {agent.status === "ACTIVE" ? "Disable" : "Enable"}
                    </button>
                  </div>
                ) : (
                  <span className="text-xs text-gray-300" title="Only this agent's owner or a manager can change it">
                    —
                  </span>
                )}
              </td>
            </tr>
          ))}
          {!loading && agents.length === 0 && (
            <tr>
              <td colSpan={5} className="py-1.5 pr-3 text-gray-400">
                No agents yet — create one and hand its token to the person responsible for that machine.
              </td>
            </tr>
          )}
          {loading && (
            <tr>
              <td colSpan={5} className="py-3 text-center text-gray-400">
                <Loader2 className="mx-auto h-4 w-4 animate-spin" />
              </td>
            </tr>
          )}
        </tbody>
      </table>
    </div>
  );
}
