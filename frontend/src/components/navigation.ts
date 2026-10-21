import type { Role } from "../api/types";
import type { MessageKey } from "../i18n";
import type { IconName } from "./Icons";

export interface NavItem {
  to: string;
  label: MessageKey;
  icon: IconName;
  /** only for this role (the API enforces the same rule) */
  role?: Role;
}

/** The pages, in sidebar order; the command palette lists the same. */
export const NAV_ITEMS: NavItem[] = [
  { to: "/", label: "nav.dashboard", icon: "dashboard" },
  { to: "/incidents", label: "nav.incidents", icon: "incidents" },
  { to: "/map", label: "nav.map", icon: "map" },
  { to: "/slo", label: "nav.slo", icon: "slo" },
  { to: "/logs", label: "nav.logs", icon: "logs" },
  { to: "/errors", label: "nav.errors", icon: "errors" },
  { to: "/traces", label: "nav.traces", icon: "traces" },
  { to: "/uptime", label: "nav.uptime", icon: "uptime" },
  { to: "/business", label: "nav.business", icon: "business" },
  { to: "/dashboards", label: "nav.boards", icon: "board" },
  { to: "/rules", label: "nav.rules", icon: "rules" },
  { to: "/reports", label: "nav.reports", icon: "report" },
  { to: "/silences", label: "nav.silences", icon: "silence" },
  { to: "/oncall", label: "nav.oncall", icon: "oncall" },
  { to: "/services", label: "nav.services", icon: "services", role: "ADMIN" },
  { to: "/users", label: "nav.users", icon: "users", role: "ADMIN" },
  { to: "/organization", label: "nav.organization", icon: "organization", role: "ADMIN" },
  { to: "/audit", label: "nav.audit", icon: "audit", role: "ADMIN" },
];

/** Not in the sidebar (reached from the user's name), but in the command palette. */
export const PROFILE_ITEM: NavItem = { to: "/profile", label: "nav.profile", icon: "users" };
