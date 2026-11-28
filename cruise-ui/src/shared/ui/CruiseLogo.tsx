import { cn } from "./utils";

/**
 * The Cruise mark — a C whose lower end turns into an approval tick — on the dark tile it lives on everywhere,
 * the browser tab included (public/favicon.svg draws the same shape). One component for the sidebar and the
 * sign-in page, so the two never drift apart.
 */
export function CruiseLogo({ variant = "inline", className }: { variant?: "inline" | "stacked"; className?: string }) {
  const stacked = variant === "stacked";
  return (
    <span className={cn("flex items-center", stacked ? "flex-col gap-3" : "gap-2.5", className)}>
      <span
        className={cn(
          "inline-grid place-items-center bg-[#0B0C0E] shrink-0 dark:ring-1 dark:ring-white/15",
          stacked ? "h-[52px] w-[52px] rounded-xl" : "h-8 w-8 rounded-lg",
        )}
      >
        <svg
          viewBox="4 10 53 48"
          width={stacked ? 34 : 21}
          height={stacked ? 31 : 19}
          aria-hidden="true"
          className="block"
        >
          <path d="M42.14 19.86 A20 20 0 1 0 31.47 53.70" fill="none" stroke="#E8E6E1" strokeWidth={6.5} strokeLinecap="round" />
          <path d="M31.47 53.70 L52.5 29.5" fill="none" stroke="#FFB224" strokeWidth={6.5} strokeLinecap="round" />
        </svg>
      </span>
      <span className={cn("font-bold leading-none tracking-tight text-gray-900", stacked ? "text-[26px]" : "text-[21px]")}>
        Cruise
      </span>
    </span>
  );
}
