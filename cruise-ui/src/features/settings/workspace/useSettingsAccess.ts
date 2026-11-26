import { useAuth } from "@/shared/hooks/useAuth";
import type { SettingsAccess } from "./sections";

/**
 * Which parts of the Settings page the person sees. The project's settings are a manager's or the project's Project
 * Manager's or Lead's — the endpoints behind them reject anyone else; those two read the Claude and AI engine key
 * sections without changing them, and what is the organization's alone stays its managers'. Agents are for the people
 * who run agents: a developer registers the machine that takes their IMPLEMENT and REVIEW work, a tester the one that
 * takes QA (who may change which row is the server's call). The project's prompts are the same people's, to read as much
 * as to change; everybody sees the prompts a task's sessions were given in the
 * Prompts section of the task's own Settings tab.
 */
export function useSettingsAccess(): SettingsAccess {
  const { hasRole } = useAuth();
  const canManageOrg = hasRole("MANAGER");
  const canManage = canManageOrg || hasRole("PROJECT_MANAGER") || hasRole("LEAD");
  return {
    canManage,
    canManageOrg,
    canSeePrompts: canManage,
    canSeeAgents: canManage || hasRole("DEVELOPER") || hasRole("QA"),
  };
}

/** The sections of a project's page only an organization manager changes: the Claude subscription and the AI engines' keys. */
export const ORG_MANAGED_SECTIONS: readonly string[] = ["claude", "ai-engine-keys"];
