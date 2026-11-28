import { useEffect, useState } from "react";

/**
 * Seconds left of a countdown — [initial] at first, then whatever the setter begins — 0 when none is running. "Resend email"
 * waits it out after each send.
 */
export function useCountdown(initial = 0): [number, (seconds: number) => void] {
  const [left, setLeft] = useState(initial);
  useEffect(() => {
    if (left <= 0) return;
    const timer = setTimeout(() => setLeft((s) => s - 1), 1000);
    return () => clearTimeout(timer);
  }, [left]);
  return [left, setLeft];
}
