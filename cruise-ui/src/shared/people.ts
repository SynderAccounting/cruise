/** A name for [email] where only the address is known: "kate.miller@…" → "Kate Miller". */
export function personName(email: string | null): string {
  if (!email) return "Someone";
  const words = email.split("@")[0].split(/[._-]+/).filter(Boolean);
  if (words.length === 0) return email;
  return words.map((word) => word.charAt(0).toUpperCase() + word.slice(1)).join(" ");
}

/** Up to two letters of [name] for an avatar. */
export function personInitials(name: string): string {
  const words = name.split(/[\s.@_-]+/).filter(Boolean);
  return words.slice(0, 2).map((word) => word.charAt(0).toUpperCase()).join("") || "?";
}

// Mid tones that white letters read on, in both themes.
const AVATAR_COLORS = ["#2563eb", "#7c3aed", "#0f766e", "#b45309", "#be185d", "#15803d", "#4338ca", "#a21caf"];

/** The same colour for the same person every time: [key] is their address. */
export function personColor(key: string): string {
  let hash = 0;
  for (const char of key) hash = (hash * 31 + char.charCodeAt(0)) | 0;
  return AVATAR_COLORS[Math.abs(hash) % AVATAR_COLORS.length];
}
