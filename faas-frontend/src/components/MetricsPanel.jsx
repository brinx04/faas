import "./metrics.css";

export default function MetricsPanel({ metrics }) {
  const { COMPLETED = 0, CANCELLED = 0, ABANDONED = 0, ...failures } = metrics?.yours.finished ?? {};
  const failed = Object.values(failures).reduce((sum, n) => sum + n, 0);
  const { usedBytes, maxBytes } = metrics?.storage ?? {};
  const items = [
    ["Workers", metrics?.workers.length],
    ["Waiting (everyone)", metrics?.waiting],
    ["Running (everyone)", metrics?.running],
    ["Completed", COMPLETED],
    ["Failed", failed],
    ["Cancelled", CANCELLED],
    ["Abandoned", ABANDONED],
    ["Storage used", maxBytes ? `${Math.round((100 * usedBytes) / maxBytes)}%` : undefined],
  ];

  return (
    <div className="metrics">
      {items.map(([label, value]) => (
        <div className="metric-card" key={label}>
          <span>{label}</span>
          <strong>{value ?? "-"}</strong>
        </div>
      ))}
    </div>
  );
}
