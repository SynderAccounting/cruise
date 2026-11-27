import { useAuth } from "@/shared/hooks/useAuth";
import type { SettingsAccess } from "./sections";

/** The project roles some part of the page is for. */
const SETTINGS_ROLES: readonly string[] = ["PROJECT_MANAGER", "LEAD", "DEVELOPER", "QA"];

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
  return settingsAccessOf(hasRole("MANAGER"), SETTINGS_ROLES.filter((role) => hasRole(role)));
}

/** The same for an organization [manager] or not holding [roles] in a project: the menu asks it of the project it links to. */
export function settingsAccessOf(manager: boolean, roles: readonly string[]): SettingsAccess {
  const canManage = manager || roles.includes("PROJECT_MANAGER") || roles.includes("LEAD");
  return {
    canManage,
    canManageOrg: manager,
    canSeePrompts: canManage,
    canSeeAgents: canManage || roles.includes("DEVELOPER") || roles.includes("QA"),
  };
}

/** Whether the page holds anything for [access]: the project's menu leaves Settings out when it holds nothing. */
export function seesProjectSettings(access: SettingsAccess): boolean {
  return access.canManage || access.canSeePrompts || access.canSeeAgents;
}

/** The sections of a project's page only an organization manager changes: the Claude subscription and the AI engines' keys. */
export const ORG_MANAGED_SECTIONS: readonly string[] = ["claude", "ai-engine-keys"];
