/** An organization's status as a sentence says it: "suspended", "closed", "not open yet". */
export function statusWord(status: string): string {
  if (status === "SUSPENDED") return "suspended";
  if (status === "ARCHIVED") return "closed";
  if (status === "PENDING") return "not open yet";
  return status.toLowerCase();
}

/** An organization's status as a chip says it: "Suspended", "Closed". */
export function statusLabel(status: string): string {
  const word = statusWord(status);
  return word.charAt(0).toUpperCase() + word.slice(1);
}

/** "Acme is suspended": the heading of an organization whose pages do not open. */
export function notActiveTitle(organization: { name: string; status: string }): string {
  return `${organization.name} is ${statusWord(organization.status)}`;
}

/** What a person in an organization that is not active can do about it. */
export const NOT_ACTIVE_HINT = "Ask the Cruise team.";
