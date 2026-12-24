import "./jobs.css";

const ACTIVE = ["QUEUED", "RUNNING"];

export default function JobStatus({ jobs, onCancel }) {
  return (
    <div className="jobs">
      <h2>Latest jobs</h2>
      <table>
        <thead>
          <tr>
            <th>ID</th>
            <th>Status</th>
            <th>Attempts</th>
            <th>Run (ms)</th>
            <th>Output</th>
          </tr>
        </thead>
        <tbody>
          {jobs.map((job) => (
            <tr key={job.id}>
              <td>{job.id.slice(0, 8)}</td>
              <td className={`status ${job.status.toLowerCase()}`}>
                {job.status}{" "}
                {ACTIVE.includes(job.status) && <button onClick={() => onCancel(job.id)}>Cancel</button>}
              </td>
              <td>{job.attempts}</td>
              <td>{job.timings?.run ?? "-"}</td>
              <td>
                <pre>{[job.output, job.error].filter(Boolean).join("\n") || "-"}</pre>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
