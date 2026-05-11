import { useEffect, useState } from "react";
import { getJobs } from "../api/faasApi";

export default function JobStatus() {
  const [jobs, setJobs] = useState([]);

  useEffect(() => {
    const id = setInterval(async () => {
      setJobs(await getJobs());
    }, 1000);
    return () => clearInterval(id);
  }, []);

  return (
    <div className="jobs">
      <h2>Jobs</h2>
      <table>
        <thead>
          <tr>
            <th>ID</th>
            <th>Status</th>
            <th>Worker</th>
            <th>Time (ms)</th>
            <th>Output</th>
          </tr>
        </thead>
        <tbody>
          {jobs.map(j => (
            <tr key={j.id}>
              <td>{j.id.slice(0, 8)}</td>
              <td className={j.status.toLowerCase()}>{j.status}</td>
              <td>{j.workerId ?? "-"}</td>
              <td>{j.executionTimeMs}</td>
              <td>
                <pre>{j.output || j.error || "-"}</pre>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
