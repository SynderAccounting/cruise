import type { ReactNode } from "react";
import { Link, type To } from "react-router-dom";
import { cn } from "@/shared/ui/utils";
import type { NotificationCatalog } from "./api";
import type { NotificationsModel } from "./model";

/** What every card of the section is drawn from. */
export interface CardProps {
  model: NotificationsModel;
  /** The value as it was before the page's changes: what changed is marked. */
  start: NotificationsModel;
  catalog: NotificationCatalog;
  disabled: boolean;
  touch: boolean;
}

/** An on/off switch as the settings rows draw it; [changed]: its state waits for Save changes. */
export function Switch({
  on,
  onChange,
  label,
  disabled = false,
  changed = false,
  touch,
  describedBy,
}: {
  on: boolean;
  onChange: (on: boolean) => void;
  label: string;
  disabled?: boolean;
  changed?: boolean;
  touch: boolean;
  describedBy?: string;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={on}
      aria-label={label}
      aria-describedby={describedBy}
      disabled={disabled}
      onClick={() => onChange(!on)}
      className={cn("flex shrink-0 items-center disabled:cursor-not-allowed", touch ? "h-11" : "h-8")}
    >
      <span
        className={cn(
          "flex items-center rounded-full p-[3px] transition-colors",
          touch ? "h-7 w-12" : "h-[22px] w-[38px]",
          on ? "justify-end bg-blue-600" : "justify-start bg-toggle-off",
          disabled && "opacity-50",
          changed && "ring-3 ring-changed-ring",
        )}
      >
        <span className={cn("rounded-full bg-white shadow", touch ? "h-[22px] w-[22px]" : "h-4 w-4")} />
      </span>
    </button>
  );
}

const BADGE_TONES = {
  gray: "border-transparent bg-gray-100 text-gray-600",
  blue: "border-transparent bg-accent-soft text-link",
  off: "border-gray-200 bg-surface-2 text-gray-600",
  changed: "border-changed-border bg-changed-soft text-changed",
};

export function Badge({ tone = "gray", children }: { tone?: keyof typeof BADGE_TONES; children: ReactNode }) {
  return <span className={cn("whitespace-nowrap rounded-md border px-1.5 text-[11px] font-semibold leading-[18px]", BADGE_TONES[tone])}>{children}</span>;
}

/** A channel a message goes to, or whom it mentions there ([mention]). */
export function Chip({ mention = false, dim = false, title, children }: { mention?: boolean; dim?: boolean; title?: string; children: ReactNode }) {
  return (
    <span
      title={title}
      className={cn(
        "inline-flex h-6 items-center whitespace-nowrap rounded-full px-2 text-xs font-medium",
        mention ? "bg-accent-soft text-link" : "bg-gray-100 text-gray-700",
        dim && "opacity-60 line-through",
      )}
    >
      {children}
    </span>
  );
}

/** Whether a connection works: a green dot, or a hollow one. */
export function Dot({ on }: { on: boolean }) {
  return <span aria-hidden="true" className={cn("h-2 w-2 shrink-0 rounded-full", on ? "bg-success" : "border-[1.5px] border-gray-500")} />;
}

/** A card of the section: its title, a line of what it is for, and its rows. */
export function Card({ id, title, description, children }: { id: string; title: string; description?: ReactNode; children: ReactNode }) {
  return (
    <section aria-labelledby={id} className="rounded-xl border border-gray-200 bg-surface">
      <div className="px-[var(--row-px)] pb-2.5 pt-[clamp(10px,var(--row-py),16px)]">
        <h3 id={id} className="text-[15px] font-semibold text-gray-900">
          {title}
        </h3>
        {description && <div className="mt-0.5 text-[13px] leading-snug text-gray-600">{description}</div>}
      </div>
      {children}
    </section>
  );
}

/** One row of a card: what it is on the left, its control on the right — under it on a narrow screen. */
export function Row({ className, children }: { className?: string; children: ReactNode }) {
  return <div className={cn("flex flex-wrap items-center gap-x-5 gap-y-2 border-t border-gray-100 px-[var(--row-px)] py-[var(--row-py)]", className)}>{children}</div>;
}

/** Set up: where a connection is made — its section on this page, or Organization settings; without a way there, who does it. */
export function SetUpLink({ to, organization, touch }: { to: To | null; organization: string; touch: boolean }) {
  if (!to) return <span className="text-[13px] text-gray-600">A manager of {organization} connects it.</span>;
  return (
    <Link
      to={to}
      className={cn(
        "inline-flex shrink-0 items-center rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-900 hover:bg-gray-50",
        touch ? "h-11" : "h-8",
      )}
    >
      Set up
    </Link>
  );
}
