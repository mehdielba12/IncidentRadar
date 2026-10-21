import { expect, type APIRequestContext } from "@playwright/test";

export const ADMIN = {
  email: process.env.E2E_ADMIN_EMAIL ?? "admin@incidentradar.local",
  password: process.env.E2E_ADMIN_PASSWORD ?? "",
};

/** Unique suffix so repeated runs never collide (service names: lowercase letters, digits, dashes). */
export const runId = () => `${Date.now().toString(36)}${Math.floor(Math.random() * 1000)}`;

/** Admin API session (Bearer token), used to prepare data quickly without the UI. */
export async function adminApi(request: APIRequestContext) {
  const login = await request.post("/api/auth/login", { data: ADMIN });
  expect(login.ok(), `admin login: ${login.status()}`).toBeTruthy();
  const headers = { Authorization: `Bearer ${(await login.json()).accessToken}` };

  return {
    async createUser(role: "VIEWER" | "DEVELOPER", password: string) {
      const email = `e2e-${role.toLowerCase()}-${runId()}@example.com`;
      const res = await request.post("/api/users", {
        headers,
        data: { email, fullName: `E2E ${role}`, role, password },
      });
      expect(res.status()).toBe(201);
      return email;
    },

    async createServiceWithKey(name: string) {
      const service = await request.post("/api/services", {
        headers,
        data: { name, environment: "STAGING", description: "E2E" },
      });
      expect(service.status()).toBe(201);
      const id = (await service.json()).id as number;
      const key = await request.post(`/api/services/${id}/keys`, { headers });
      return { id, key: (await key.json()).key as string };
    },

    /** Disables a test service, so its silence afterwards does not open "no heartbeat" incidents. */
    async disableService(id: number) {
      await request.patch(`/api/services/${id}`, { headers, data: { active: false } });
    },

    async waitForOpenIncident(serviceId: number, timeoutMs = 60_000) {
      const deadline = Date.now() + timeoutMs;
      while (Date.now() < deadline) {
        const res = await request.get(`/api/incidents?open=true&serviceId=${serviceId}`, { headers });
        const incidents = (await res.json()) as { id: number; title: string }[];
        if (incidents.length > 0) return incidents[0]!;
        await new Promise((r) => setTimeout(r, 2_000));
      }
      throw new Error(`no incident opened for service ${serviceId} within ${timeoutMs} ms`);
    },
  };
}

/** Sends a batch of events with an ingestion key, as a monitored application would. */
export async function ingest(request: APIRequestContext, key: string, events: object[]) {
  const res = await request.post("/api/ingest/batch", {
    headers: { "X-Ingestion-Key": key },
    data: { events },
  });
  expect(res.status()).toBe(202);
}

export function event(type: string, fields: object = {}, secondsAgo = 5) {
  return {
    type,
    eventId: crypto.randomUUID(),
    timestamp: new Date(Date.now() - secondsAgo * 1000).toISOString(),
    ...fields,
  };
}
