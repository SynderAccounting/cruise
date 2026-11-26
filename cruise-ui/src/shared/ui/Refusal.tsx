import { useId, type ReactNode } from "react";
import { Tooltip, type TooltipSide } from "./Tooltip";

/** What a control spreads on itself while it is refused: inert yet focusable, and described by why. Empty while it is not. */
export interface RefusedProps {
  "aria-disabled"?: true;
  "aria-describedby"?: string;
}

/**
 * A control the person may not use now, and why — a refused action says why on the page. The reason is the tooltip, on
 * hover and on focus, and the control's accessible description; the control takes `aria-disabled` rather than `disabled`, so
 * it keeps its focus and its tooltip, and its click handler checks [reason] itself. Not refused, [hint] is the tooltip, if
 * there is one. [children] renders the control with the props to spread on it.
 */
export function Refusal({
  reason,
  hint,
  side = "top",
  className,
  children,
}: {
  reason: string | null | undefined;
  hint?: ReactNode;
  side?: TooltipSide;
  className?: string;
  children: (refused: RefusedProps) => ReactNode;
}) {
  const id = useId();
  if (!reason) {
    return hint ? (
      <Tooltip content={hint} side={side} className={className}>
        {children({})}
      </Tooltip>
    ) : (
      <>{children({})}</>
    );
  }
  return (
    <Tooltip content={reason} side={side} className={className}>
      {children({ "aria-disabled": true, "aria-describedby": id })}
      <span id={id} hidden>
        {reason}
      </span>
    </Tooltip>
  );
}
