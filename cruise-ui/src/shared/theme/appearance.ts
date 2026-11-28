import { create } from "zustand";

export type ThemeChoice = "light" | "dark" | "system";
export type Density = "comfortable" | "compact";

/**
 * Plain strings in this browser's storage, not Zustand-persist JSON: index.html reads them before React loads, so a page
 * opens in its theme with no white flash. The same names are in that script — change both together.
 */
export const THEME_KEY = "cruise-theme";
export const DENSITY_KEY = "cruise-density";

const THEMES: readonly ThemeChoice[] = ["light", "dark", "system"];
const DENSITIES: readonly Density[] = ["comfortable", "compact"];
const DARK_QUERY = "(prefers-color-scheme: dark)";

function stored<T extends string>(key: string, allowed: readonly T[], fallback: T): T {
  try {
    const value = localStorage.getItem(key);
    return allowed.find((choice) => choice === value) ?? fallback;
  } catch {
    return fallback;
  }
}

function store(key: string, value: string) {
  try {
    localStorage.setItem(key, value);
  } catch {
    // A private window or blocked storage: the choice holds for this page only.
  }
}

function deviceIsDark(): boolean {
  return typeof window !== "undefined" && window.matchMedia?.(DARK_QUERY).matches === true;
}

/** The theme a page shows: [theme] itself, or the device's when it is System. */
export function resolveTheme(theme: ThemeChoice, systemDark: boolean): "light" | "dark" {
  if (theme === "system") return systemDark ? "dark" : "light";
  return theme;
}

interface AppearanceState {
  theme: ThemeChoice;
  density: Density;
  /** Whether the device asks for dark — what System follows. */
  systemDark: boolean;
  resolved: "light" | "dark";
  setTheme: (theme: ThemeChoice) => void;
  setDensity: (density: Density) => void;
}

const initialTheme = stored(THEME_KEY, THEMES, "system");
const initialSystemDark = deviceIsDark();

/**
 * The person's appearance in this browser: Light / Dark / System and Comfortable / Compact. Every change lands on `<html>`
 * (`data-theme`, `data-density`), which index.css reads; another tab of the portal picks it up through the storage event.
 */
export const useAppearance = create<AppearanceState>((set, get) => ({
  theme: initialTheme,
  density: stored(DENSITY_KEY, DENSITIES, "comfortable"),
  systemDark: initialSystemDark,
  resolved: resolveTheme(initialTheme, initialSystemDark),
  setTheme: (theme) => {
    store(THEME_KEY, theme);
    set({ theme, resolved: resolveTheme(theme, get().systemDark) });
  },
  setDensity: (density) => {
    store(DENSITY_KEY, density);
    set({ density });
  },
}));

function applyToDocument({ resolved, density }: AppearanceState) {
  const root = document.documentElement;
  root.dataset.theme = resolved;
  root.dataset.density = density;
}

if (typeof window !== "undefined") {
  applyToDocument(useAppearance.getState());
  useAppearance.subscribe(applyToDocument);
  window.matchMedia?.(DARK_QUERY).addEventListener("change", (event) => {
    useAppearance.setState((state) => ({ systemDark: event.matches, resolved: resolveTheme(state.theme, event.matches) }));
  });
  window.addEventListener("storage", (event) => {
    if (event.key === THEME_KEY) {
      const theme = stored(THEME_KEY, THEMES, "system");
      useAppearance.setState((state) => ({ theme, resolved: resolveTheme(theme, state.systemDark) }));
    } else if (event.key === DENSITY_KEY) {
      useAppearance.setState({ density: stored(DENSITY_KEY, DENSITIES, "comfortable") });
    }
  });
}
