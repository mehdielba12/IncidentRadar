// Interface language (French or English), without a library: a typed dictionary per language, and `t()`.
//
// `t()` reads the current language at call time, so plain modules (formatters, post-mortem builder) translate
// as well as components. Changing the language re-renders the whole application (see LanguageProvider).

import { useSyncExternalStore } from "react";
import { en } from "./en";
import { fr, type MessageKey } from "./fr";

export type Lang = "fr" | "en";
export const LANGS: { id: Lang; label: string }[] = [
  { id: "fr", label: "Français" },
  { id: "en", label: "English" },
];

const STORAGE_KEY = "ir_lang";
const MESSAGES: Record<Lang, Record<MessageKey, string>> = { fr, en };
const listeners = new Set<() => void>();

/** The saved choice, else the browser's language; French outside a browser (unit tests). */
function initialLang(): Lang {
  if (typeof window === "undefined") return "fr";
  try {
    const saved = window.localStorage.getItem(STORAGE_KEY);
    if (saved === "fr" || saved === "en") return saved;
  } catch {
    // storage unavailable (private mode…): fall back to the browser's language
  }
  return navigator.language?.toLowerCase().startsWith("fr") ? "fr" : "en";
}

let current: Lang = initialLang();
if (typeof document !== "undefined") document.documentElement.lang = current;

export function getLang(): Lang {
  return current;
}

/** BCP 47 locale for numbers and dates. */
export function locale(): string {
  return current === "fr" ? "fr-FR" : "en-GB";
}

export function setLang(lang: Lang) {
  if (lang === current) return;
  current = lang;
  try {
    window.localStorage.setItem(STORAGE_KEY, lang);
  } catch {
    // the choice simply lasts until the page is reloaded
  }
  if (typeof document !== "undefined") document.documentElement.lang = lang;
  listeners.forEach((listener) => listener());
}

export function useLang(): Lang {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getLang,
    getLang,
  );
}

export type Params = Record<string, string | number>;

/**
 * Translates `key`, replacing `{name}` by `params.name`. A message with `||` has a singular and a plural form,
 * chosen by `params.count` (French treats 0 and 1 as singular, English only 1).
 */
export function t(key: MessageKey, params?: Params): string {
  let message = MESSAGES[current][key] ?? fr[key] ?? key;
  if (message.includes("||")) {
    const [one, other] = message.split("||");
    const count = Number(params?.count ?? 0);
    const singular = current === "fr" ? Math.abs(count) < 2 : count === 1;
    message = (singular ? one : other) ?? message;
  }
  if (!params) return message;
  return message.replace(/\{(\w+)\}/g, (match, name: string) =>
    name in params ? (name === "count" && typeof params.count === "number" ? formatNumber(params.count) : String(params[name])) : match,
  );
}

function formatNumber(n: number): string {
  return n.toLocaleString(locale());
}

export type { MessageKey };
