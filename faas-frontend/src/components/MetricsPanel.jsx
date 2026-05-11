import "./metrics.css";

export default function MetricsPanel({ metrics }) {
  const items = [
    ["Workers", metrics.workerCount],
    ["Queue", metrics.queueSize],
    ["Running", metrics.runningJobs],
    ["Completed", metrics.completedJobs],
    ["Failed", metrics.failedJobs],
    ["Timeouts", metrics.timeouts],
    ["Total Jobs", metrics.totalJobs],
    ["Avg Time (ms)", metrics.avgExecutionTimeMs],
  ];

  return (
    <div className="metrics">
      {items.map(([label, value]) => (
        <div className="metric-card" key={label}>
          <span>{label}</span>
          <strong>{value ?? 0}</strong>
        </div>
      ))}
    </div>
  );
}
