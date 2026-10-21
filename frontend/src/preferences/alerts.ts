// How this browser announces new incidents: desktop notifications and a short sound. Per browser, since the
// permission to notify belongs to the browser.
import { useSyncExternalStore } from "react";

export interface AlertPreferences {
  desktop: boolean;
  sound: boolean;
}

const STORAGE_KEY = "ir_alerts";
const listeners = new Set<() => void>();

function load(): AlertPreferences {
  try {
    const saved = JSON.parse(window.localStorage.getItem(STORAGE_KEY) ?? "{}") as Partial<AlertPreferences>;
    return { desktop: saved.desktop === true, sound: saved.sound === true };
  } catch {
    return { desktop: false, sound: false };
  }
}

let current: AlertPreferences = typeof window === "undefined" ? { desktop: false, sound: false } : load();

export function getAlertPreferences(): AlertPreferences {
  return current;
}

export function setAlertPreferences(next: AlertPreferences) {
  current = next;
  try {
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
  } catch {
    // kept for this page only
  }
  listeners.forEach((listener) => listener());
}

export function useAlertPreferences(): AlertPreferences {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getAlertPreferences,
    getAlertPreferences,
  );
}

/** Asks the browser for permission; false when refused or unsupported. */
export async function requestDesktopPermission(): Promise<boolean> {
  if (typeof Notification === "undefined") return false;
  if (Notification.permission === "granted") return true;
  if (Notification.permission === "denied") return false;
  return (await Notification.requestPermission()) === "granted";
}

/** Two short tones, synthesized: no audio file to ship. */
export function playAlertSound() {
  try {
    const context = new AudioContext();
    [880, 660].forEach((frequency, i) => {
      const oscillator = context.createOscillator();
      const gain = context.createGain();
      oscillator.frequency.value = frequency;
      oscillator.connect(gain).connect(context.destination);
      const start = context.currentTime + i * 0.18;
      gain.gain.setValueAtTime(0.0001, start);
      gain.gain.exponentialRampToValueAtTime(0.15, start + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.0001, start + 0.16);
      oscillator.start(start);
      oscillator.stop(start + 0.17);
    });
    setTimeout(() => void context.close(), 600);
  } catch {
    // audio unavailable (autoplay policy before any interaction): silently skip
  }
}
