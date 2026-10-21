import { useMutation } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { ApiError, api } from "../api/client";
import type { Me } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { LANGS, setLang, t, useLang, type Lang } from "../i18n";
import { formatDateTime } from "../lib/format";
import { toast } from "../lib/toast";
import {
  playAlertSound,
  requestDesktopPermission,
  setAlertPreferences,
  useAlertPreferences,
} from "../preferences/alerts";
import { setTheme, useTheme, type Theme } from "../preferences/theme";

/** What every user manages for themselves. */
export default function ProfilePage() {
  const { user } = useAuth();
  if (!user) return null;
  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("profile.title")}</h1>
          <div className="meta">
            {user.email} · {t(`role.${user.role}` as const)} · {user.organization.name} ·{" "}
            {t("profile.since", { date: formatDateTime(user.createdAt) })}
          </div>
        </div>
      </div>
      <div className="grid profile-grid">
        <IdentityForm user={user} />
        <PreferencesForm />
        <AlertsForm />
        <PasswordForm />
        <SessionsCard />
      </div>
    </>
  );
}

function IdentityForm({ user }: { user: Me }) {
  const { refresh } = useAuth();
  const [name, setName] = useState(user.fullName);
  const save = useMutation({
    mutationFn: () => api<Me>("/api/auth/me", { method: "PATCH", body: { fullName: name.trim() } }),
    onSuccess: () => {
      toast.success(t("common.saved"));
      return refresh();
    },
  });
  function submit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }
  return (
    <form className="card grid" style={{ gap: 12 }} onSubmit={submit}>
      <h2 style={{ margin: 0 }}>{t("profile.identity")}</h2>
      <label>
        {t("common.fullName")}
        <input required maxLength={120} value={name} onChange={(e) => setName(e.target.value)} />
      </label>
      <div>
        <button className="primary" type="submit" disabled={save.isPending || name.trim() === user.fullName}>
          {t("common.save")}
        </button>
      </div>
      {save.isError && <div className="error-box">{save.error.message}</div>}
    </form>
  );
}

function PreferencesForm() {
  const lang = useLang();
  const theme = useTheme();
  return (
    <div className="card grid" style={{ gap: 12 }}>
      <div>
        <h2 style={{ margin: 0 }}>{t("profile.preferences")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("profile.preferencesText")}
        </p>
      </div>
      <label>
        {t("lang.label")}
        <select value={lang} onChange={(e) => setLang(e.target.value as Lang)}>
          {LANGS.map((l) => (
            <option key={l.id} value={l.id}>
              {l.label}
            </option>
          ))}
        </select>
      </label>
      <fieldset className="choice-group">
        <legend>{t("theme.label")}</legend>
        {(["light", "dark", "system"] as Theme[]).map((option) => (
          <label key={option} className={`choice ${theme === option ? "selected" : ""}`}>
            <input type="radio" name="theme" checked={theme === option} onChange={() => setTheme(option)} />
            <span className={`theme-swatch theme-swatch-${option}`} aria-hidden="true" />
            {t(`theme.${option}` as const)}
          </label>
        ))}
      </fieldset>
    </div>
  );
}

function AlertsForm() {
  const preferences = useAlertPreferences();
  const [denied, setDenied] = useState(false);
  const supported = typeof Notification !== "undefined";

  async function toggleDesktop(enabled: boolean) {
    if (enabled && !(await requestDesktopPermission())) {
      setDenied(true);
      return;
    }
    setDenied(false);
    setAlertPreferences({ ...preferences, desktop: enabled });
  }

  return (
    <div className="card grid" style={{ gap: 12 }}>
      <div>
        <h2 style={{ margin: 0 }}>{t("profile.alerts")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("profile.alertsText")}
        </p>
      </div>
      <label className="switch">
        <input
          type="checkbox"
          checked={preferences.desktop}
          disabled={!supported}
          onChange={(e) => void toggleDesktop(e.target.checked)}
        />
        <span className="switch-track" aria-hidden="true" />
        {t("profile.desktop")}
      </label>
      {!supported && <span className="meta">{t("profile.desktopUnsupported")}</span>}
      {denied && <div className="error-box">{t("profile.desktopDenied")}</div>}
      <div className="row">
        <label className="switch">
          <input
            type="checkbox"
            checked={preferences.sound}
            onChange={(e) => setAlertPreferences({ ...preferences, sound: e.target.checked })}
          />
          <span className="switch-track" aria-hidden="true" />
          {t("profile.sound")}
        </label>
        <button type="button" className="link" onClick={playAlertSound}>
          {t("profile.testSound")}
        </button>
      </div>
    </div>
  );
}

function PasswordForm() {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [confirm, setConfirm] = useState("");
  const change = useMutation({
    mutationFn: () =>
      api("/api/auth/password", { method: "POST", body: { currentPassword: current, newPassword: next } }),
    onSuccess: () => {
      toast.success(t("profile.passwordChanged"));
      setCurrent("");
      setNext("");
      setConfirm("");
    },
  });
  const mismatch = confirm.length > 0 && confirm !== next;

  function submit(event: FormEvent) {
    event.preventDefault();
    if (!mismatch) change.mutate();
  }

  const error =
    change.error instanceof ApiError && change.error.status === 400
      ? t("profile.wrongPassword")
      : change.error instanceof ApiError && change.error.status === 429
        ? t("login.tooMany")
        : change.error?.message;
  return (
    <form className="card grid" style={{ gap: 12 }} onSubmit={submit}>
      <div>
        <h2 style={{ margin: 0 }}>{t("profile.password")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("profile.passwordText")}
        </p>
      </div>
      <label>
        {t("profile.currentPassword")}
        <input
          type="password"
          required
          autoComplete="current-password"
          value={current}
          onChange={(e) => setCurrent(e.target.value)}
        />
      </label>
      <label>
        {t("profile.newPassword")}
        <input
          type="password"
          required
          minLength={12}
          maxLength={128}
          autoComplete="new-password"
          value={next}
          onChange={(e) => setNext(e.target.value)}
        />
      </label>
      <label>
        {t("profile.confirmPassword")}
        <input
          type="password"
          required
          autoComplete="new-password"
          value={confirm}
          onChange={(e) => setConfirm(e.target.value)}
          aria-invalid={mismatch}
        />
        {mismatch && <span className="field-error">{t("profile.mismatch")}</span>}
      </label>
      <div>
        <button className="primary" type="submit" disabled={change.isPending || mismatch}>
          {t("profile.changePassword")}
        </button>
      </div>
      {change.isError && <div className="error-box">{error}</div>}
    </form>
  );
}

function SessionsCard() {
  const { logout } = useAuth();
  return (
    <div className="card grid" style={{ gap: 12 }}>
      <div>
        <h2 style={{ margin: 0 }}>{t("profile.sessions")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("profile.sessionsText")}
        </p>
      </div>
      <div>
        <button className="danger" onClick={() => void logout()}>
          {t("profile.logoutEverywhere")}
        </button>
      </div>
    </div>
  );
}
