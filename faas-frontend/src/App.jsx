import { useEffect, useState } from "react";
import CodeEditor from "./components/CodeEditor";
import JobStatus from "./components/JobStatus";
import MetricsPanel from "./components/MetricsPanel";
import { submitJob, getJobStatus, getMetrics } from "./api/faasApi";

export default function App() {
  const [code, setCode] = useState(`public class Main {
    public static void main(String[] args) {
        System.out.println("Frontend + Backend WORKS");
    }
}`);
  const [job, setJob] = useState(null);
  const [metrics, setMetrics] = useState(null);
  const [loading, setLoading] = useState(false);

  // Poll metrics every 3s
  useEffect(() => {
    const interval = setInterval(async () => {
      try {
        const m = await getMetrics();
        setMetrics(m);
      } catch {}
    }, 3000);
    return () => clearInterval(interval);
  }, []);

  // Poll job status
  useEffect(() => {
    if (!job || job.status === "COMPLETED") return;

    const interval = setInterval(async () => {
      const updated = await getJobStatus(job.jobId);
      setJob(updated);
    }, 2000);

    return () => clearInterval(interval);
  }, [job]);

  const run = async () => {
    try {
      setLoading(true);
      const jobId = await submitJob(code);
      setJob({ jobId, status: "SUBMITTED", result: "" });
    } catch (e) {
      alert(e.message);
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="container">
      <h1>🚀 FaaS Platform</h1>

      <MetricsPanel metrics={metrics} />

      <CodeEditor
        code={code}
        setCode={setCode}
        onRun={run}
        loading={loading}
      />

      <JobStatus job={job} />
    </div>
  );
}
