// Load test of the ingestion API (k6).
//
//   docker run --rm -i --network incidentradar_default \
//     -e ADMIN_EMAIL=... -e ADMIN_PASSWORD=... -e RATE=10 -e EVENTS=5 -e DURATION=10m \
//     grafana/k6:1.3.0 run - < loadtest/ingest-load.js
//
// RATE batches per second × EVENTS per batch = events per second (default 10 × 5 = 50 ev/s,
// the target of the specification). Batches are spread over several ingestion keys of a dedicated
// "loadtest" service, so the per-key rate limit (20 batches/s) is not what is being measured.

import http from "k6/http";
import { check, fail } from "k6";
import { uuidv4 } from "https://jslib.k6.io/k6-utils/1.4.0/index.js";

const API = __ENV.API_URL || "http://api:8080";
const RATE = Number(__ENV.RATE || 10);
const EVENTS = Number(__ENV.EVENTS || 5);
const KEYS = Number(__ENV.KEYS || Math.max(2, Math.ceil(RATE / 5)));

export const options = {
  scenarios: {
    ingest: {
      executor: "constant-arrival-rate",
      rate: RATE,
      timeUnit: "1s",
      duration: __ENV.DURATION || "10m",
      preAllocatedVUs: 20,
      maxVUs: 200,
    },
  },
  thresholds: {
    http_req_failed: ["rate<0.01"],
    "http_req_duration{name:ingest}": ["p(95)<500"],
  },
  summaryTrendStats: ["avg", "med", "p(95)", "p(99)", "max"],
};

const json = { headers: { "Content-Type": "application/json" } };

/** Creates (or reuses) the "loadtest" service and fresh ingestion keys. */
export function setup() {
  const login = http.post(`${API}/api/auth/login`, JSON.stringify({ email: __ENV.ADMIN_EMAIL, password: __ENV.ADMIN_PASSWORD }), json);
  check(login, { "admin login": (r) => r.status === 200 }) || fail("admin login failed");
  const auth = { headers: { ...json.headers, Authorization: `Bearer ${login.json("accessToken")}` } };

  http.post(`${API}/api/services`, JSON.stringify({ name: "loadtest", environment: "STAGING", description: "k6 load test" }), auth);
  const service = http.get(`${API}/api/services`, auth).json().find((s) => s.name === "loadtest");
  // Disabled between runs (see teardown), so its silence does not open "no heartbeat" incidents.
  http.patch(`${API}/api/services/${service.id}`, JSON.stringify({ active: true }), auth);
  const keys = [];
  for (let i = 0; i < KEYS; i++) {
    keys.push(http.post(`${API}/api/services/${service.id}/keys`, null, auth).json("key"));
  }
  return { keys, startedAt: new Date().toISOString(), serviceId: service.id, auth };
}

function event(i) {
  const base = { eventId: uuidv4(), timestamp: new Date().toISOString() };
  const r = Math.random();
  if (i === 0 && Math.random() < 0.2) return { ...base, type: "heartbeat" };
  if (r < 0.7) {
    return {
      ...base,
      type: "request",
      route: ["/api/products", "/api/products/{id}", "/api/orders"][i % 3],
      status: Math.random() < 0.01 ? 500 : 200,
      durationMs: Math.round(20 + Math.random() * 180),
    };
  }
  const error = Math.random() < 0.1;
  return {
    ...base,
    type: "log",
    level: error ? "ERROR" : "INFO",
    message: error ? "Timeout calling the payment provider" : `Order ${Math.floor(Math.random() * 1e6)} created`,
    requestId: uuidv4(),
  };
}

export default function (data) {
  const events = Array.from({ length: EVENTS }, (_, i) => event(i));
  const res = http.post(`${API}/api/ingest/batch`, JSON.stringify({ events }), {
    headers: { ...json.headers, "X-Ingestion-Key": data.keys[__ITER % data.keys.length] },
    tags: { name: "ingest" },
  });
  check(res, {
    "202 accepted": (r) => r.status === 202,
    "all events stored": (r) => r.status === 202 && r.json("accepted") === EVENTS,
  });
}

export function teardown(data) {
  http.patch(`${API}/api/services/${data.serviceId}`, JSON.stringify({ active: false }), data.auth);
  console.log(`Load test started at ${data.startedAt}; query received_at - ts in PostgreSQL for the collection delay.`);
}
