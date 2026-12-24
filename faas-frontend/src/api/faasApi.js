// Same origin: Vite's proxy in development and nginx in Compose pass /api to the server.
const API = "/api/v1";

// Kept only for this browser tab. The key is never put in a URL.
const KEY = "faas-api-key";
export const getKey = () => sessionStorage.getItem(KEY) ?? "";
export const setKey = (key) => sessionStorage.setItem(KEY, key.trim());

async function request(path, options = {}) {
  const headers = { ...options.headers, Authorization: `Bearer ${getKey()}` };
  const res = await fetch(API + path, { ...options, headers });
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(body.error ?? `Request failed (HTTP ${res.status})`);
  return body;
}

export function submitJob(code, timeoutSeconds) {
  return request("/jobs", {
    method: "POST",
    headers: { "Content-Type": "application/json", "Idempotency-Key": crypto.randomUUID() },
    body: JSON.stringify({ code, timeoutSeconds }),
  });
}

export const cancelJob = (id) => request(`/jobs/${id}/cancel`, { method: "POST" });
export const getJobs = () => request("/jobs?limit=50");
export const getMetrics = () => request("/metrics");
