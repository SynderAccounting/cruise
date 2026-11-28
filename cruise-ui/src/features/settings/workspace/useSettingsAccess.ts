import { useAuth } from "@/shared/hooks/useAuth";
import { DEMO_REFUSAL, DEMO_ROLE } from "@/shared/roles";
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
 * Prompts section of the task's own Settings tab. A demo account sees the project's settings, its prompts and its agents
 * and changes none of them, whatever project role it holds.
 */
export function useSettingsAccess(): SettingsAccess {
  const { hasRole } = useAuth();
  return settingsAccessOf(hasRole("MANAGER"), SETTINGS_ROLES.filter((role) => hasRole(role)), hasRole(DEMO_ROLE));
}

/**
 * The same for an organization [manager] or not holding [roles] in a project, a [demo] account or not: the menu asks it of
 * the project it links to.
 */
export function settingsAccessOf(manager: boolean, roles: readonly string[], demo = false): SettingsAccess {
  const canManage = !demo && (manager || roles.includes("PROJECT_MANAGER") || roles.includes("LEAD"));
  return {
    canManage,
    canManageOrg: manager && !demo,
    canSeePrompts: canManage || demo,
    canSeeAgents: canManage || demo || roles.includes("DEVELOPER") || roles.includes("QA"),
    canSeeSettings: canManage || demo,
    readOnly: demo ? DEMO_REFUSAL : null,
  };
}

/** Whether the page holds anything for [access]: the project's menu leaves Settings out when it holds nothing. */
export function seesProjectSettings(access: SettingsAccess): boolean {
  return access.canSeeSettings || access.canSeePrompts || access.canSeeAgents;
}

/** The sections of a project's page only an organization manager changes: the Claude subscription and the AI engines' keys. */
export const ORG_MANAGED_SECTIONS: readonly string[] = ["claude", "ai-engine-keys"];
