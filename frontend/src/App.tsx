import { Fragment, Suspense, lazy, type ReactNode } from "react";
import { Navigate, Route, Routes } from "react-router";
import type { Role } from "./api/types";
import { useAuth } from "./auth/AuthContext";
import { PageSkeleton } from "./components/Feedback";
import Layout from "./components/Layout";
import { useLang } from "./i18n";
import { usePreferenceSync } from "./preferences/sync";
import LoginPage from "./pages/LoginPage";

// Pages are loaded on demand: the login page stays light, and the charting library is only
// downloaded by the pages that draw charts.
const DashboardPage = lazy(() => import("./pages/DashboardPage"));
const IncidentPage = lazy(() => import("./pages/IncidentPage"));
const IncidentsPage = lazy(() => import("./pages/IncidentsPage"));
const LogsPage = lazy(() => import("./pages/LogsPage"));
const MapPage = lazy(() => import("./pages/MapPage"));
const PostmortemPage = lazy(() => import("./pages/PostmortemPage"));
const SloPage = lazy(() => import("./pages/SloPage"));
const RulesPage = lazy(() => import("./pages/RulesPage"));
const ServicesPage = lazy(() => import("./pages/ServicesPage"));
const UsersPage = lazy(() => import("./pages/UsersPage"));
const OrganizationPage = lazy(() => import("./pages/OrganizationPage"));
const ProfilePage = lazy(() => import("./pages/ProfilePage"));
const InvitePage = lazy(() => import("./pages/InvitePage"));
const SilencesPage = lazy(() => import("./pages/SilencesPage"));
const OnCallPage = lazy(() => import("./pages/OnCallPage"));
const TracesPage = lazy(() => import("./pages/TracesPage"));
const TracePage = lazy(() => import("./pages/TracePage"));
const StatusPage = lazy(() => import("./pages/StatusPage"));
const UptimePage = lazy(() => import("./pages/UptimePage"));
const ErrorsPage = lazy(() => import("./pages/ErrorsPage"));
const ReportsPage = lazy(() => import("./pages/ReportsPage"));
const AuditPage = lazy(() => import("./pages/AuditPage"));
const BusinessMetricsPage = lazy(() => import("./pages/BusinessMetricsPage"));
const BoardsPage = lazy(() => import("./pages/BoardsPage"));
const BoardPage = lazy(() => import("./pages/BoardPage"));
const BusinessMetricPage = lazy(() => import("./pages/BusinessMetricPage"));
const ErrorPage = lazy(() => import("./pages/ErrorPage"));
const UptimeCheckPage = lazy(() => import("./pages/UptimeCheckPage"));

/** Hides a route from roles that may not use it. The API enforces the same rule. */
function RequireRole({ role, children }: { role: Role; children: ReactNode }) {
  const { user } = useAuth();
  return user?.role === role ? children : <Navigate to="/" replace />;
}

export default function App() {
  const { user, loading } = useAuth();
  // A new language re-renders every page with its texts.
  const lang = useLang();
  usePreferenceSync(user);

  if (loading) return <div className="boot" aria-busy="true" />;
  if (!user) {
    return (
      <Suspense fallback={<div className="boot" aria-busy="true" />}>
        <Routes key={lang}>
          <Route path="/invite/:token" element={<InvitePage />} />
          <Route path="/status/:slug" element={<StatusPage />} />
          <Route path="*" element={<LoginPage />} />
        </Routes>
      </Suspense>
    );
  }

  return (
    <Fragment key={lang}>
    <Suspense fallback={<PageSkeleton />}>
      <Routes>
      <Route element={<Layout />}>
        <Route index element={<DashboardPage />} />
        <Route path="incidents" element={<IncidentsPage />} />
        <Route path="incidents/:id" element={<IncidentPage />} />
        <Route path="incidents/:id/postmortem" element={<PostmortemPage />} />
        <Route path="map" element={<MapPage />} />
        <Route path="slo" element={<SloPage />} />
        <Route path="logs" element={<LogsPage />} />
        <Route path="rules" element={<RulesPage />} />
        <Route path="traces" element={<TracesPage />} />
        <Route path="traces/:requestId" element={<TracePage />} />
        <Route path="silences" element={<SilencesPage />} />
        <Route path="uptime" element={<UptimePage />} />
        <Route path="errors" element={<ErrorsPage />} />
        <Route path="reports" element={<ReportsPage />} />
        <Route path="business" element={<BusinessMetricsPage />} />
        <Route path="business/:serviceId/:name" element={<BusinessMetricPage />} />
        <Route path="dashboards" element={<BoardsPage />} />
        <Route path="dashboards/:id" element={<BoardPage />} />
        <Route path="reports/:week" element={<ReportsPage />} />
        <Route path="errors/:id" element={<ErrorPage />} />
        <Route path="uptime/:id" element={<UptimeCheckPage />} />
        <Route path="oncall" element={<OnCallPage />} />
        <Route
          path="services"
          element={
            <RequireRole role="ADMIN">
              <ServicesPage />
            </RequireRole>
          }
        />
        <Route
          path="users"
          element={
            <RequireRole role="ADMIN">
              <UsersPage />
            </RequireRole>
          }
        />
        <Route
          path="organization"
          element={
            <RequireRole role="ADMIN">
              <OrganizationPage />
            </RequireRole>
          }
        />
        <Route
          path="audit"
          element={
            <RequireRole role="ADMIN">
              <AuditPage />
            </RequireRole>
          }
        />
        <Route path="profile" element={<ProfilePage />} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
      <Route path="/invite/:token" element={<InvitePage />} />
      <Route
        path="/status/:slug"
        element={
          <Suspense fallback={<div className="boot" aria-busy="true" />}>
            <StatusPage />
          </Suspense>
        }
      />
      </Routes>
    </Suspense>
    </Fragment>
  );
}
