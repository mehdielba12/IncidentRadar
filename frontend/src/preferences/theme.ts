// Light, dark, or the system's choice. Stored per browser; applied as <html data-theme> (see styles/theme.css).
import { useSyncExternalStore } from "react";

export type Theme = "light" | "dark" | "system";

const STORAGE_KEY = "ir_theme";
const listeners = new Set<() => void>();

function stored(): Theme {
  try {
    const value = window.localStorage.getItem(STORAGE_KEY);
    if (value === "light" || value === "dark" || value === "system") return value;
  } catch {
    // storage unavailable: follow the system
  }
  return "system";
}

let current: Theme = typeof window === "undefined" ? "system" : stored();

function apply() {
  if (typeof document === "undefined") return;
  if (current === "system") document.documentElement.removeAttribute("data-theme");
  else document.documentElement.setAttribute("data-theme", current);
}
apply();

export function getTheme(): Theme {
  return current;
}

/** The theme actually shown: "system" resolved with the browser's preference. */
export function effectiveTheme(): "light" | "dark" {
  if (current !== "system") return current;
  return typeof window !== "undefined" && window.matchMedia?.("(prefers-color-scheme: dark)").matches ? "dark" : "light";
}

export function setTheme(theme: Theme) {
  current = theme;
  try {
    window.localStorage.setItem(STORAGE_KEY, theme);
  } catch {
    // the choice lasts until the page is reloaded
  }
  apply();
  listeners.forEach((listener) => listener());
}

/** Light ↔ dark, from what is currently shown. */
export function toggleTheme() {
  setTheme(effectiveTheme() === "dark" ? "light" : "dark");
}

export function useTheme(): Theme {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getTheme,
    getTheme,
  );
}
