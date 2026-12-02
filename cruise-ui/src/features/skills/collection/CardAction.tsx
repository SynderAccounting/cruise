import type { ReactNode } from "react";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";

const ACTION = "inline-flex h-11 items-center gap-1.5 rounded-lg border px-3 text-[13px] font-medium tablet:h-8";

/**
 * A button on a collection's card, [label] its accessible name. Refused ([refusal]), it stays in sight and focusable, inert,
 * and says why; [busy], it is off while its work runs. [danger] marks one that takes something away, [attention] one that
 * has something new to offer (an update). [onClick] gets the button, for a dialog to hand the focus back to.
 */
export function CardAction({
  label,
  refusal,
  busy = false,
  danger = false,
  attention = false,
  onClick,
  children,
}: {
  label: string;
  refusal: string | null;
  busy?: boolean;
  danger?: boolean;
  attention?: boolean;
  onClick: (button: HTMLButtonElement) => void;
  children: ReactNode;
}) {
  return (
    <Refusal reason={refusal}>
      {(refused) => (
        <button
          type="button"
          {...refused}
          aria-label={label}
          onClick={(event) => !refusal && onClick(event.currentTarget)}
          disabled={busy}
          className={cn(
            ACTION,
            attention ? "border-amber-300 bg-amber-50 font-semibold text-amber-800 hover:bg-amber-100" : "border-gray-300 bg-surface text-gray-800 hover:bg-gray-50",
            danger && "text-red-700",
            (refusal || busy) && cn("cursor-not-allowed opacity-50", attention ? "hover:bg-amber-50" : "hover:bg-surface"),
          )}
        >
          {children}
        </button>
      )}
    </Refusal>
  );
}
