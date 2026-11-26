import { Monitor, Moon, Sun, type LucideIcon } from "lucide-react";
import { Tooltip } from "@/shared/ui/Tooltip";
import { cn } from "@/shared/ui/utils";
import { useAppearance, type ThemeChoice } from "./appearance";

const CHOICES: { id: ThemeChoice; label: string; icon: LucideIcon }[] = [
  { id: "light", label: "Light", icon: Sun },
  { id: "dark", label: "Dark", icon: Moon },
  { id: "system", label: "System", icon: Monitor },
];

/**
 * Light / Dark / System for this browser, an icon each: its name is the button's tooltip and its accessible name. System
 * follows the device; its tooltip says which theme that is right now.
 *
 * The three share the whole width they are given, a third each, on no ground of their own: only the one under the pointer
 * is shaded, as a link of the sidebar is. The theme in use is the icon drawn dark and a little heavier; the other two are
 * muted.
 */
export function ThemeSwitcher({ className }: { className?: string }) {
  const theme = useAppearance((s) => s.theme);
  const resolved = useAppearance((s) => s.resolved);
  const setTheme = useAppearance((s) => s.setTheme);

  return (
    <div role="group" aria-label="Theme" className={cn("flex w-full gap-1", className)}>
      {CHOICES.map(({ id, label, icon: Icon }) => {
        const pressed = theme === id;
        const name = id === "system" ? `System theme — now ${resolved}` : `${label} theme`;
        return (
          // The tooltip's own wrapper is what the row lays out: it takes the third, and the button fills it.
          <Tooltip key={id} content={name} side="top" className="min-w-0 flex-1">
            <button
              type="button"
              aria-pressed={pressed}
              aria-label={name}
              onClick={() => setTheme(id)}
              className={cn(
                "flex h-8 w-full items-center justify-center rounded-lg transition-colors hover:bg-gray-100",
                pressed ? "text-gray-900" : "text-gray-500 hover:text-gray-900",
              )}
            >
              <Icon className="h-4 w-4" strokeWidth={pressed ? 2.25 : 1.75} aria-hidden="true" />
            </button>
          </Tooltip>
        );
      })}
    </div>
  );
}
