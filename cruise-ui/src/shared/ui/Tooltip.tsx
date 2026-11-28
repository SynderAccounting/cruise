import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { cn } from "./utils";

export type TooltipSide = "top" | "bottom" | "left" | "right";

type Side = TooltipSide;

interface Props {
  content: React.ReactNode;
  side?: Side;
  delay?: number;
  className?: string;
  children: React.ReactNode;
}

/** Distance between the trigger and the bubble, and the margin it keeps from the viewport edge. */
const GAP = 8;
const EDGE = 8;

/** Which edge of the bubble the arrow sits on, given where the bubble ended up. */
const ARROW_SIDE: Record<Side, string> = {
  top: "top-full border-t-gray-900 border-x-transparent border-b-transparent",
  bottom: "bottom-full border-b-gray-900 border-x-transparent border-t-transparent",
  left: "left-full border-l-gray-900 border-y-transparent border-r-transparent",
  right: "right-full border-r-gray-900 border-y-transparent border-l-transparent",
};

/**
 * Hover/focus tooltip rendered in a PORTAL on document.body, positioned fixed.
 *
 * It used to be an absolutely-positioned child of the trigger, which meant any ancestor with
 * `overflow-hidden` cut it off — the Repositories card on a task did exactly that, clipping the
 * approvals tooltip at the section's bottom edge so half the text was unreadable. No z-index fixes
 * that; leaving the clipping context does. The bubble is also kept inside the viewport, so a trigger
 * near an edge no longer pushes its text off-screen.
 */
export function Tooltip({ content, side = "top", delay = 120, className, children }: Props) {
  const [visible, setVisible] = useState(false);
  const [pos, setPos] = useState<{ left: number; top: number; arrow: number; placed: Side } | null>(null);
  const timer = useRef<number | null>(null);
  const triggerRef = useRef<HTMLSpanElement>(null);
  const bubbleRef = useRef<HTMLSpanElement>(null);

  const show = () => {
    if (timer.current) window.clearTimeout(timer.current);
    timer.current = window.setTimeout(() => setVisible(true), delay);
  };
  const hide = () => {
    if (timer.current) {
      window.clearTimeout(timer.current);
      timer.current = null;
    }
    setVisible(false);
    setPos(null);
  };

  useEffect(() => () => {
    if (timer.current) window.clearTimeout(timer.current);
  }, []);

  // Measured, then placed: the bubble renders once off-screen so its real size is known, which is what
  // makes both the side placement and the viewport clamp exact instead of a guess at its width.
  useLayoutEffect(() => {
    if (!visible) return;
    const place = () => {
      const trigger = triggerRef.current?.getBoundingClientRect();
      const bubble = bubbleRef.current?.getBoundingClientRect();
      if (!trigger || !bubble) return;
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      const cx = trigger.left + trigger.width / 2;
      const cy = trigger.top + trigger.height / 2;

      // Flip when the chosen side has no room — a tooltip pinned to the top of the screen is the same
      // unreadable result as a clipped one.
      let placed = side;
      if (side === "top" && trigger.top - bubble.height - GAP < EDGE) placed = "bottom";
      if (side === "bottom" && trigger.bottom + bubble.height + GAP > vh - EDGE) placed = "top";
      if (side === "left" && trigger.left - bubble.width - GAP < EDGE) placed = "right";
      if (side === "right" && trigger.right + bubble.width + GAP > vw - EDGE) placed = "left";

      let left: number;
      let top: number;
      switch (placed) {
        case "top":
          left = cx - bubble.width / 2;
          top = trigger.top - bubble.height - GAP;
          break;
        case "bottom":
          left = cx - bubble.width / 2;
          top = trigger.bottom + GAP;
          break;
        case "left":
          left = trigger.left - bubble.width - GAP;
          top = cy - bubble.height / 2;
          break;
        default:
          left = trigger.right + GAP;
          top = cy - bubble.height / 2;
      }
      left = Math.min(Math.max(left, EDGE), Math.max(EDGE, vw - bubble.width - EDGE));
      top = Math.min(Math.max(top, EDGE), Math.max(EDGE, vh - bubble.height - EDGE));
      // The arrow follows the trigger rather than the bubble's middle, so a clamped bubble still points
      // at what it describes.
      const arrow = placed === "top" || placed === "bottom" ? cx - left : cy - top;
      setPos({ left, top, arrow, placed });
    };
    place();
    // Fixed coordinates go stale the moment anything moves underneath them.
    window.addEventListener("scroll", place, true);
    window.addEventListener("resize", place);
    return () => {
      window.removeEventListener("scroll", place, true);
      window.removeEventListener("resize", place);
    };
  }, [visible, side, content]);

  if (!content) return <>{children}</>;

  return (
    <>
      <span
        ref={triggerRef}
        className={cn("inline-flex", className)}
        onMouseEnter={show}
        onMouseLeave={hide}
        onFocus={show}
        onBlur={hide}
      >
        {children}
      </span>
      {visible &&
        createPortal(
          <span
            ref={bubbleRef}
            role="tooltip"
            style={pos ? { left: pos.left, top: pos.top } : { left: -9999, top: -9999 }}
            className={cn(
              "pointer-events-none fixed z-[100] max-w-xs w-max",
              "px-2.5 py-1.5 rounded-md text-xs font-medium leading-snug",
              "bg-fg text-surface shadow-lg ring-1 ring-black/5",
              "transition-opacity duration-150",
              pos ? "opacity-100" : "opacity-0",
            )}
          >
            {content}
            {pos && (
              <span
                aria-hidden="true"
                className={cn("absolute w-0 h-0 border-[5px]", ARROW_SIDE[pos.placed])}
                style={
                  pos.placed === "top" || pos.placed === "bottom"
                    ? { left: pos.arrow, transform: "translateX(-50%)" }
                    : { top: pos.arrow, transform: "translateY(-50%)" }
                }
              />
            )}
          </span>,
          document.body,
        )}
    </>
  );
}
