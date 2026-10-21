import { Suspense, useState } from "react";
import { Link, NavLink, Outlet, useLocation } from "react-router";
import { useAuth } from "../auth/AuthContext";
import { t } from "../i18n";
import Assistant from "./Assistant";
import CommandPalette from "./CommandPalette";
import DemoBar from "./DemoBar";
import { PageSkeleton, Toaster } from "./Feedback";
import { NavIcon } from "./Icons";
import IncidentNotifier, { useOpenIncidents } from "./IncidentNotifier";
import { useLiveEvents } from "../lib/live";
import { NAV_ITEMS } from "./navigation";
import Shortcuts from "./Shortcuts";
import Topbar from "./Topbar";

export function RadarIcon({ size = 22 }: { size?: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 32 32"
      aria-hidden="true"
      className="radar-icon"
    >
      <circle
        cx="16"
        cy="16"
        r="13"
        fill="none"
        stroke="#3b82f6"
        strokeWidth="3"
      />
      <circle
        cx="16"
        cy="16"
        r="7"
        fill="none"
        stroke="#3b82f6"
        strokeWidth="2"
        opacity=".6"
      />
      <path
        className="radar-sweep"
        d="M16 16 L16 3 A13 13 0 0 1 27.3 9.5 Z"
        fill="#60a5fa"
        opacity=".35"
      />
      <circle cx="16" cy="16" r="3" fill="#60a5fa" />
    </svg>
  );
}

const initials = (name: string) =>
  name
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((part) => part[0]!.toUpperCase())
    .join("");

export default function Layout() {
  const { user, logout } = useAuth();
  const location = useLocation();
  useLiveEvents();
  const openIncidents = useOpenIncidents().data ?? [];
  const critical = openIncidents.some((i) => i.severity === "CRITICAL");
  const linkClass = ({ isActive }: { isActive: boolean }) =>
    isActive ? "nav-link active" : "nav-link";
  const items = NAV_ITEMS.filter(
    (item) => !item.role || item.role === user?.role,
  );
  const firstAdmin = items.findIndex((item) => item.role);
  // On a phone the links fold behind a menu button, so pages start at the top of the screen.
  const [menuOpen, setMenuOpen] = useState(false);

  return (
    <div className="app">
      <nav className="sidebar" aria-label={t("nav.main")}>
        <div className="brand">
          <RadarIcon /> IncidentRadar
        </div>
        {user && (
          <div className="org-name" title={t("nav.organizationTitle")}>
            {user.organization.name}
          </div>
        )}
        <button
          className="icon-button menu-toggle"
          aria-expanded={menuOpen}
          aria-controls="nav-links"
          onClick={() => setMenuOpen((open) => !open)}
        >
          <NavIcon name="menu" size={20} />
          <span className="sr-only">{t("nav.menu")}</span>
          {openIncidents.length > 0 && (
            <span
              className={`nav-badge ${critical ? "critical" : ""}`}
              aria-hidden="true"
            >
              {openIncidents.length}
            </span>
          )}
        </button>
        <div
          id="nav-links"
          className={menuOpen ? "nav-links open" : "nav-links"}
        >
          {items.map((item, index) => (
            <div key={item.to} style={{ display: "contents" }}>
              {index === firstAdmin && (
                <div className="nav-section">{t("nav.admin")}</div>
              )}
              <NavLink
                to={item.to}
                end={item.to === "/"}
                className={linkClass}
                onClick={() => setMenuOpen(false)}
              >
                <NavIcon name={item.icon} size={17} />
                <span className="nav-label">{t(item.label)}</span>
                {item.to === "/incidents" && openIncidents.length > 0 && (
                  <span
                    className={`nav-badge ${critical ? "critical" : ""}`}
                    aria-label={t("nav.openCount", {
                      count: openIncidents.length,
                    })}
                  >
                    {openIncidents.length}
                  </span>
                )}
              </NavLink>
            </div>
          ))}
        </div>
        <div className="sidebar-footer">
          <Link to="/profile" className="profile-link" title={t("nav.profile")}>
            <span className="avatar" aria-hidden="true">
              {user ? initials(user.fullName) : ""}
            </span>
            <span className="who-block">
              <span className="who" title={user?.email}>
                {user?.fullName}
              </span>
              <span className="role">
                {user && t(`role.${user.role}` as const)}
              </span>
            </span>
          </Link>
          <button
            className="icon-button logout"
            onClick={() => void logout()}
            title={t("nav.logout")}
          >
            <NavIcon name="logout" size={16} />
            <span className="sr-only">{t("nav.logout")}</span>
          </button>
        </div>
      </nav>
      <main className="main">
        <Topbar />
        <DemoBar />
        <Suspense fallback={<PageSkeleton />}>
          <div className="page" key={location.pathname}>
            <Outlet />
          </div>
        </Suspense>
      </main>
      <IncidentNotifier />
      <CommandPalette />
      <Assistant />
      <Shortcuts />
      <Toaster />
    </div>
  );
}
