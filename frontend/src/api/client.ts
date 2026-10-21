// Thin fetch wrapper: parses JSON and RFC 9457 problem details.
//
// The session is an HttpOnly cookie set by the API at login: this code never sees the token, so a
// script injected into the page could not steal it. Every request carries the X-Requested-With
// header, which the API requires on state-changing requests authenticated by the cookie (CSRF).

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

let onUnauthorized: () => void = () => {};

/** Called when the API answers 401 (expired or revoked session). */
export function setUnauthorizedHandler(handler: () => void) {
  onUnauthorized = handler;
}

type Query = Record<string, string | number | undefined | null>;

export function withQuery(path: string, query?: Query): string {
  if (!query) return path;
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null && value !== "") params.set(key, String(value));
  }
  const qs = params.toString();
  return qs ? `${path}?${qs}` : path;
}

export async function api<T>(path: string, options: { method?: string; body?: unknown; query?: Query } = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: "application/json", "X-Requested-With": "IncidentRadar" };
  if (options.body !== undefined) headers["Content-Type"] = "application/json";

  const response = await fetch(withQuery(path, options.query), {
    method: options.method ?? "GET",
    headers,
    credentials: "same-origin",
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
  });

  if (response.status === 401 && !path.startsWith("/api/auth/login") && !path.startsWith("/api/auth/signup")) {
    onUnauthorized();
  }
  if (!response.ok) {
    let message = `Erreur ${response.status}`;
    try {
      const problem = await response.json();
      message = problem.detail ?? problem.title ?? message;
    } catch {
      // no JSON body
    }
    throw new ApiError(response.status, message);
  }
  if (response.status === 204) return undefined as T;
  return (await response.json()) as T;
}
