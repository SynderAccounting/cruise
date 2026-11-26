import type { ReactNode } from "react";
import { cn } from "@/shared/ui/utils";
import type { Tone } from "./profileParts";

/** A card of My profile, under its heading; the other parts here are what its cards share: small print, a state line. */
export function ProfileCard({
  id,
  title,
  sub,
  children,
  className,
}: {
  id: string;
  title: ReactNode;
  sub?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section aria-labelledby={id} className={cn("flex min-w-0 flex-col gap-4 rounded-xl border border-border bg-surface p-4 tablet:p-[18px] desktop:p-5", className)}>
      <div>
        <h2 id={id} className="text-base font-semibold text-fg tablet:text-[15px]">
          {title}
        </h2>
        {sub && <p className="mt-0.5 text-[13px] text-faint">{sub}</p>}
      </div>
      {children}
    </section>
  );
}

/** The small print under a card. */
export function Foot({ children }: { children: ReactNode }) {
  return <p className="text-xs text-faint">{children}</p>;
}

/** A state with its dot: green works, amber needs a look, grey nothing yet. */
export function StateLine({ tone, children, className }: { tone: Tone; children: ReactNode; className?: string }) {
  return (
    <span className={cn("flex items-start gap-2 text-[13px]", tone === "ok" ? "text-success" : tone === "warn" ? "text-changed" : "text-muted", className)}>
      <Dot tone={tone} />
      <span className="min-w-0 whitespace-pre-line [overflow-wrap:anywhere]">{children}</span>
    </span>
  );
}

export function Dot({ tone }: { tone: Tone }) {
  return (
    <span
      aria-hidden="true"
      className={cn("mt-[5px] h-2 w-2 shrink-0 rounded-full", tone === "ok" ? "bg-success" : tone === "warn" ? "bg-changed" : "bg-gray-400")}
    />
  );
}
