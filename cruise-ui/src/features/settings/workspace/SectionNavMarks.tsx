import { cn } from "@/shared/ui/utils";
import { useConnectionCheck } from "../hooks";
import type { NavSection } from "./SectionNav";

/**
 * Whether [section]'s connection works now: `down` once its check said no, `checking` while it is asked, else by its
 * values — set or not. The check is the card's own ([useConnectionCheck]): asked once for both, when every value is set.
 */
function useConnectionTone(section: NavSection): "ok" | "down" | "checking" | "off" {
  const check = useConnectionCheck(section.check?.name ?? "", section.check?.level, !!section.check && !!section.connected);
  if (!section.check || !section.connected) return section.connected ? "ok" : "off";
  if (check.data) return check.data.status === "UP" ? "ok" : "down";
  if (check.isFetching) return "checking";
  // The check itself was refused, or has not been asked: nothing is known beyond the values.
  return "off";
}

export function Dot({ section }: { section: NavSection }) {
  const tone = useConnectionTone(section);
  // A connection always has its dot; a page only when it says whether it holds anything, as Skills does.
  if (section.kind !== "connection" && section.connected === undefined) return null;
  return (
    <span
      aria-hidden="true"
      className={cn(
        "h-2 w-2 shrink-0 rounded-full border-[1.5px]",
        tone === "ok" ? "border-green-600 bg-green-600" : tone === "down" ? "border-red-600 bg-red-600" : "border-gray-400 bg-transparent",
        tone === "checking" && "animate-pulse",
      )}
    />
  );
}

/** On the right of an item: what its section says of itself — or, for a connection whose check failed, that it is not working. */
export function Right({ section, className }: { section: NavSection; className: string }) {
  const tone = useConnectionTone(section);
  if (tone === "down") return <span className={cn(className, "text-red-700")}>Not working</span>;
  if (!section.right) return null;
  return <span className={cn(className, "text-gray-500")}>{section.right}</span>;
}

export function Changed({ section }: { section: NavSection }) {
  if (!section.dirty) return null;
  return <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500" aria-label="Unsaved changes" />;
}
