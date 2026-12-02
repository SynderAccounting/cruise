/** How the audit pages name an action and a module. */
const ACTION_LABELS: Record<string, string> = {
  "create-settings": "Create Settings",
  "update-settings": "Update Settings",
  "delete-settings": "Delete Settings",
  // The settings pages' saves, one key each: a value set on its own level, a project's override, a reset to the organization's.
  "set-setting": "Set Setting",
  "override-setting": "Override Setting",
  "reset-setting": "Reset Setting to Organization",
  "set-platform-setting": "Set Platform Setting",
  "update-platform-setting": "Update Platform Setting",
  "reveal-platform-setting": "Reveal Platform Setting",
  "create-user": "Create User",
  "update-user": "Update User",
  "delete-user": "Delete User",
  "create-member": "Add Person",
  "update-member": "Update Member",
  "delete-account": "Delete Account",
  "change-password": "Change Password",
  "register": "Register",
  "disable-account": "Disable Account",
  "enable-account": "Enable Account",
  "grant-platform-admin": "Grant Platform Admin",
  "revoke-platform-admin": "Revoke Platform Admin",
  "delete-project": "Delete Project",
};

/** Actions by an old name of theirs, with the name they have now: the rows written under the old one read as the new. */
const RENAMED_ACTIONS: Record<string, string> = {
  "set expert mode": "set phase skills",
};

const MODULE_LABELS: Record<string, string> = {
  delivery: "Delivery",
  settings: "Settings",
  users: "Users",
  members: "Members",
  platform: "Platform",
};

/** [action] by the name it has now: an old row of a renamed action reads as the action does today. */
export function currentAction(action: string): string {
  return RENAMED_ACTIONS[action] ?? action;
}

export function formatAction(action: string): string {
  const current = currentAction(action);
  return ACTION_LABELS[current] ?? current.replace(/-/g, " ").replace(/\b\w/g, (c) => c.toUpperCase());
}

export function formatModule(module: string | null): string {
  if (!module) return "—";
  return MODULE_LABELS[module] ?? module;
}
