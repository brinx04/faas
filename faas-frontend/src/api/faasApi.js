const BASE_URL = "http://localhost:8080";

/* =========================
   SUBMIT JOBS
   ========================= */

export async function submitBatch(code, count = 1, timeout = 3) {
  const res = await fetch(`${BASE_URL}/run/batch`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      code,
      count,
      timeout,
    }),
  });

  if (!res.ok) {
    const body = await res.json().catch(() => ({}));
    throw new Error(body.error ?? `Submitting failed (HTTP ${res.status})`);
  }

  return res.json();
}

/* =========================
   FETCH JOBS
   ========================= */

export async function getJobs() {
  const res = await fetch(`${BASE_URL}/jobs`);

  if (!res.ok) {
    throw new Error("Failed to fetch jobs");
  }

  return res.json();
}

/* =========================
   FETCH METRICS
   ========================= */

export async function getMetrics() {
  const res = await fetch(`${BASE_URL}/metrics`);

  if (!res.ok) {
    throw new Error("Failed to fetch metrics");
  }

  return res.json();
}
