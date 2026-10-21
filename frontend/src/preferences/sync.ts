// Language and theme follow the account: applied at sign-in, saved when changed, so another browser opens the
// same way. Without a saved choice, the browser's own preference is kept.
import { useEffect, useRef } from "react";
import { api } from "../api/client";
import type { Me } from "../api/types";
import { getLang, setLang, useLang } from "../i18n";
import { getTheme, setTheme, useTheme } from "./theme";

export function usePreferenceSync(user: Me | null) {
  const lang = useLang();
  const theme = useTheme();
  /** The account this browser synced with, and what the account holds. */
  const saved = useRef<{ userId: number; locale: string | null; theme: string } | null>(null);

  // The account's choices win when a user signs in.
  useEffect(() => {
    if (!user || saved.current?.userId === user.id) return;
    saved.current = { userId: user.id, locale: user.locale ?? getLang(), theme: user.theme ?? getTheme() };
    if (user.locale && user.locale !== getLang()) setLang(user.locale);
    if (user.theme && user.theme !== getTheme()) setTheme(user.theme);
  }, [user]);

  // Later changes are saved to the account (a failure only costs the sync, never the change itself).
  useEffect(() => {
    const account = saved.current;
    if (!user || !account || account.userId !== user.id) return;
    const body: Record<string, string> = {};
    if (lang !== account.locale) body.locale = lang;
    if (theme !== account.theme) body.theme = theme;
    if (Object.keys(body).length === 0) return;
    saved.current = { userId: user.id, locale: lang, theme };
    void api("/api/auth/me", { method: "PATCH", body }).catch(() => undefined);
  }, [lang, theme, user]);
}
