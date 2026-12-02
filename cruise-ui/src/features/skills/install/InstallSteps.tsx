import { Check } from "lucide-react";
import { cn } from "@/shared/ui/utils";

const STEPS = ["Source", "What it holds", "Installed"];

/** Install skill's three steps, [current] marked and the ones before it done. */
export function InstallSteps({ current }: { current: number }) {
  return (
    <ol aria-label="Steps" className="flex flex-wrap items-center gap-2 text-[13px]">
      {STEPS.map((label, index) => {
        const state = index < current ? "done" : index === current ? "current" : "ahead";
        return (
          <li key={label} aria-current={state === "current" ? "step" : undefined} className="flex items-center gap-2">
            {index > 0 && (
              <span aria-hidden="true" className="text-gray-300">
                —
              </span>
            )}
            <span
              aria-hidden="true"
              className={cn(
                "grid h-[22px] w-[22px] place-items-center rounded-full text-xs font-semibold",
                state === "current" ? "bg-blue-600 text-white" : state === "done" ? "bg-green-100 text-green-700" : "border border-gray-300 text-gray-500",
              )}
            >
              {state === "done" ? <Check className="h-3 w-3" /> : index + 1}
            </span>
            <span className={cn(state === "current" ? "font-semibold text-gray-900" : "text-gray-600")}>{label}</span>
          </li>
        );
      })}
    </ol>
  );
}
