import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";
import { ApiError, api, setUnauthorizedHandler } from "../api/client";
import type { Me, SignupForm } from "../api/types";

interface AuthState {
  user: Me | null;
  loading: boolean;
  login: (email: string, password: string) => Promise<void>;
  /** Creates an organization and signs its first administrator in. */
  signup: (form: SignupForm) => Promise<void>;
  /** Re-reads the user and organization, after renaming it for instance. */
  refresh: () => Promise<void>;
  /** Public demo only: a read-only session without an account. */
  visit: () => Promise<void>;
  logout: () => Promise<void>;
}

const AuthContext = createContext<AuthState | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<Me | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    setUnauthorizedHandler(() => setUser(null));
    // The session cookie, if any, is sent automatically: ask the API who we are.
    api<Me>("/api/auth/me")
      .then(setUser)
      .catch(() => setUser(null))
      .finally(() => setLoading(false));
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    await api("/api/auth/login", { method: "POST", body: { email, password } });
    setUser(await api<Me>("/api/auth/me"));
  }, []);

  const signup = useCallback(async (form: SignupForm) => {
    await api("/api/auth/signup", { method: "POST", body: form });
    setUser(await api<Me>("/api/auth/me"));
  }, []);

  const refresh = useCallback(async () => {
    setUser(await api<Me>("/api/auth/me"));
  }, []);

  const visit = useCallback(async () => {
    await api("/api/demo/session", { method: "POST" });
    setUser(await api<Me>("/api/auth/me"));
  }, []);

  const logout = useCallback(async () => {
    try {
      await api("/api/auth/logout", { method: "POST" });
    } catch (e) {
      if (!(e instanceof ApiError)) throw e;
    } finally {
      setUser(null);
    }
  }, []);

  const value = useMemo(
    () => ({ user, loading, login, signup, refresh, visit, logout }),
    [user, loading, login, signup, refresh, visit, logout],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthState {
  const context = useContext(AuthContext);
  if (!context) throw new Error("useAuth must be used inside AuthProvider");
  return context;
}

/** Developers and administrators change things; viewers read (the API enforces the same rule). */
export function useCanWrite(): boolean {
  const { user } = useAuth();
  return user?.role === "DEVELOPER" || user?.role === "ADMIN";
}
