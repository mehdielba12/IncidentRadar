import { useQuery } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { ApiError, api } from "../api/client";
import type { AuthOptions, DemoStatus, SignupForm } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { NavIcon } from "../components/Icons";
import { RadarIcon } from "../components/Layout";
import { LANGS, setLang, t, useLang, type Lang } from "../i18n";
import { effectiveTheme, toggleTheme, useTheme } from "../preferences/theme";

const EMPTY_SIGNUP: SignupForm = { organizationName: "", fullName: "", email: "", password: "" };
const SSO_ERRORS = ["email_not_verified", "account_disabled", "no_account", "provider_error"] as const;

/** The reason an SSO sign-in failed, read once from the URL the API redirected to, then removed from it. */
function takeSsoError(): string | null {
  const params = new URLSearchParams(window.location.search);
  const code = params.get("sso_error");
  if (!code) return null;
  params.delete("sso_error");
  const rest = params.toString();
  window.history.replaceState(null, "", window.location.pathname + (rest ? `?${rest}` : ""));
  const known = SSO_ERRORS.find((c) => c === code) ?? "provider_error";
  return t(`sso.${known}` as const);
}

export default function LoginPage() {
  const { login, signup, visit } = useAuth();
  const demo = useQuery({ queryKey: ["demo"], queryFn: () => api<DemoStatus>("/api/demo") });
  const options = useQuery({ queryKey: ["auth-options"], queryFn: () => api<AuthOptions>("/api/auth/options") });
  const [mode, setMode] = useState<"login" | "signup">("login");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [form, setForm] = useState<SignupForm>(EMPTY_SIGNUP);
  const [error, setError] = useState<string | null>(takeSsoError);
  const [submitting, setSubmitting] = useState(false);
  const signingUp = mode === "signup";
  const set = (key: keyof SignupForm) => (e: { target: { value: string } }) => setForm({ ...form, [key]: e.target.value });

  async function submit(event: FormEvent) {
    event.preventDefault();
    setSubmitting(true);
    setError(null);
    try {
      if (signingUp) await signup(form);
      else await login(email, password);
    } catch (e) {
      setError(errorMessage(e, signingUp));
    } finally {
      setSubmitting(false);
    }
  }

  function switchMode() {
    setError(null);
    setMode(signingUp ? "login" : "signup");
  }

  const providers = options.data?.ssoProviders ?? [];
  return (
    <div className="login-page">
      <aside className="login-hero" aria-hidden="true">
        <div className="hero-radar">
          <RadarIcon size={120} />
        </div>
        <h2 className="hero-title">IncidentRadar</h2>
        <p className="hero-tagline">{t("login.tagline")}</p>
        <ul className="hero-features">
          {(["login.feature1", "login.feature2", "login.feature3"] as const).map((key) => (
            <li key={key}>
              <NavIcon name="check" size={16} /> {t(key)}
            </li>
          ))}
        </ul>
      </aside>

      <div className="login-side">
        <LoginPreferences />
        <form className="card login-card" onSubmit={submit}>
          <div className="row" style={{ fontSize: 18, fontWeight: 700 }}>
            <RadarIcon size={28} /> IncidentRadar
          </div>
          <p className="meta" style={{ margin: 0 }}>
            {signingUp ? t("login.signupSubtitle") : t("login.subtitle")}
          </p>
          {signingUp ? (
            <>
              <label>
                {t("login.organization")}
                <input
                  required
                  maxLength={100}
                  autoComplete="organization"
                  placeholder={t("login.organizationPlaceholder")}
                  value={form.organizationName}
                  onChange={set("organizationName")}
                />
              </label>
              <label>
                {t("common.fullName")}
                <input required maxLength={120} autoComplete="name" value={form.fullName} onChange={set("fullName")} />
              </label>
              <label>
                {t("common.email")}
                <input required type="email" autoComplete="username" value={form.email} onChange={set("email")} />
              </label>
              <label>
                {t("common.password")}
                <input
                  required
                  type="password"
                  autoComplete="new-password"
                  minLength={12}
                  maxLength={128}
                  value={form.password}
                  onChange={set("password")}
                />
                <PasswordStrength password={form.password} />
              </label>
            </>
          ) : (
            <>
              <label>
                {t("common.email")}
                <input
                  type="email"
                  autoComplete="username"
                  required
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                />
              </label>
              <label>
                {t("common.password")}
                <input
                  type="password"
                  autoComplete="current-password"
                  required
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                />
              </label>
            </>
          )}
          {error && (
            <div className="error-box" role="alert">
              {error}
            </div>
          )}
          <button className="primary" type="submit" disabled={submitting}>
            {signingUp
              ? submitting
                ? t("login.signupSubmitting")
                : t("login.signupSubmit")
              : submitting
                ? t("login.submitting")
                : t("login.submit")}
          </button>
          {providers.length > 0 && (
            <div className="sso-buttons">
              <div className="divider">{t("login.or")}</div>
              {providers.map((p) => (
                <a key={p.id} className="btn" href={`/api/auth/oidc/authorize/${encodeURIComponent(p.id)}`}>
                  {t("login.sso", { name: p.name })}
                </a>
              ))}
            </div>
          )}
          {options.data?.signupEnabled && (
            <div className="switch-mode">
              {signingUp ? t("login.hasAccount") : t("login.noAccount")}{" "}
              <button type="button" className="link" onClick={switchMode}>
                {signingUp ? t("login.toLogin") : t("login.toSignup")}
              </button>
            </div>
          )}
          {demo.data?.enabled && !signingUp && (
            <div className="demo-entry">
              <div className="meta">{t("login.demoText")}</div>
              <button
                type="button"
                disabled={submitting}
                onClick={() => {
                  setError(null);
                  visit().catch(() => setError(t("login.demoUnavailable")));
                }}
              >
                {t("login.demoButton")}
              </button>
            </div>
          )}
        </form>
      </div>
    </div>
  );
}

/** Four bars filling up with length and variety: a nudge, the API enforces the 12-character minimum. */
function PasswordStrength({ password }: { password: string }) {
  if (!password) return <span className="meta">{t("login.passwordHint")}</span>;
  const variety = [/[a-z]/, /[A-Z]/, /\d/, /[^A-Za-z0-9]/].filter((r) => r.test(password)).length;
  const score = password.length < 12 ? 1 : Math.min(4, 1 + Math.floor(password.length / 16) + Math.max(0, variety - 1));
  return (
    <span className="strength" data-score={score}>
      {[1, 2, 3, 4].map((i) => (
        <span key={i} className={i <= score ? "on" : ""} />
      ))}
      <span className="meta">{password.length < 12 ? t("login.passwordHint") : ""}</span>
    </span>
  );
}

function LoginPreferences() {
  const lang = useLang();
  useTheme();
  const dark = effectiveTheme() === "dark";
  return (
    <div className="login-prefs">
      <label className="icon-select" title={t("lang.label")}>
        <NavIcon name="globe" size={16} />
        <select aria-label={t("lang.label")} value={lang} onChange={(e) => setLang(e.target.value as Lang)}>
          {LANGS.map((l) => (
            <option key={l.id} value={l.id}>
              {l.label}
            </option>
          ))}
        </select>
      </label>
      <button className="icon-button" onClick={toggleTheme} aria-label={t("theme.label")} title={t("theme.label")}>
        <NavIcon name={dark ? "moon" : "sun"} size={17} />
      </button>
    </div>
  );
}

function errorMessage(e: unknown, signingUp: boolean): string {
  if (e instanceof ApiError && e.status === 429) return t("login.tooMany");
  if (!signingUp) return t("login.invalid");
  if (e instanceof ApiError && e.status === 409) return t("login.emailTaken");
  return e instanceof Error ? e.message : t("login.signupFailed");
}
