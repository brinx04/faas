const BASE_URL = "http://localhost:8080";

export async function submitJob(code) {
  const res = await fetch(`${BASE_URL}/run`, {
    method: "POST",
    headers: {
      "Content-Type": "text/plain",
    },
    body: code,
  });

  if (!res.ok) {
    throw new Error("Failed to submit job");
  }

  const text = await res.text();
  return text.split(":").pop().trim(); // extract jobId
}

export async function getJobStatus(jobId) {
  const res = await fetch(`${BASE_URL}/status/${jobId}`);
  if (!res.ok) {
    throw new Error("Failed to fetch job status");
  }
  return res.json();
}

export async function getMetrics() {
  const res = await fetch(`${BASE_URL}/metrics`);
  if (!res.ok) {
    throw new Error("Failed to fetch metrics");
  }
  return res.json();
}