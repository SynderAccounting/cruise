import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { AlertTriangle } from "lucide-react";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { skillsLibraryPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";

/** A setting of the page, as a link: its section opens with the setting ([field]) brought into view. */
export function SettingLink({ field, children }: { field: string; children: ReactNode }) {
  return (
    <Link to={{ search: `?field=${encodeURIComponent(field)}` }} className="font-medium text-link hover:underline">
      {children}
    </Link>
  );
}

/**
 * The way to the organization's library of skills, a section of Organization settings, for one of its managers; [fallback]
 * said to anyone else.
 */
export function InstallLink({ className, fallback }: { className?: string; fallback?: string }) {
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const orgSlug = useOrgSlug();
  if (!manager) return fallback ? <>{fallback}</> : null;
  return (
    <Link to={skillsLibraryPath(orgSlug)} className={cn("text-[13px] font-medium text-link hover:underline", className)}>
      Install skills
    </Link>
  );
}

/** What holds for the phases' skills: amber, a reason some are skipped; gray, a plain word. */
export function Note({ tone = "amber", children }: { tone?: "amber" | "gray"; children: ReactNode }) {
  return (
    <div
      role="note"
      className={cn(
        "flex items-start gap-2.5 rounded-xl border px-4 py-3 text-[13px] leading-relaxed",
        tone === "amber" ? "border-changed-border bg-changed-soft text-gray-800" : "border-gray-200 bg-surface text-gray-700",
      )}
    >
      {tone === "amber" && <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-changed" aria-hidden="true" />}
      <div className="min-w-0 flex-1">{children}</div>
    </div>
  );
}
