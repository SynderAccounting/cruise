import type { ReactNode } from "react";
import { AlertTriangle, Check } from "lucide-react";
import { cn } from "@/shared/ui/utils";

const PILL_TONES = {
  gray: "border-transparent bg-gray-100 text-gray-700",
  blue: "border-transparent bg-accent-soft text-link",
  amber: "border-amber-200 bg-amber-50 text-amber-800",
  red: "border-red-200 bg-red-50 text-red-700",
};

/** A short word beside a skill or a collection: where it comes from, "runs a script", "required". */
export function Pill({ tone = "gray", title, children }: { tone?: keyof typeof PILL_TONES; title?: string; children: ReactNode }) {
  return (
    <span title={title} className={cn("inline-flex h-5 shrink-0 items-center whitespace-nowrap rounded-full border px-2 text-[11px] font-semibold", PILL_TONES[tone])}>
      {children}
    </span>
  );
}

/** A line under a skill or a collection that warns: it may need setup, it is skipped, it was not installed. */
export function Warning({ tone = "amber", id, children }: { tone?: "amber" | "red"; id?: string; children: ReactNode }) {
  return (
    <p
      id={id}
      className={cn("mt-1 flex items-start gap-1.5 text-xs font-medium", tone === "red" ? "text-red-700" : "text-amber-800 dark:text-amber-300")}
    >
      <AlertTriangle className="mt-px h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      <span className="min-w-0 whitespace-pre-line">{children}</span>
    </p>
  );
}

/** A skill's state in the library: Ready, or Not installed with the reason. */
export function SkillState({ ready, error }: { ready: boolean; error: string | null }) {
  if (ready) {
    return (
      <span className="inline-flex items-center gap-1.5 text-[13px] font-semibold text-success">
        <Check className="h-3.5 w-3.5" aria-hidden="true" /> Ready
      </span>
    );
  }
  return (
    <span className="block max-w-[260px]">
      <span className="block text-[13px] font-semibold text-red-700">Not installed</span>
      {error && <span className="mt-0.5 block text-[13px] leading-snug text-gray-600">{error}</span>}
    </span>
  );
}
