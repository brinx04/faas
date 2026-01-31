export default function MetricsPanel({ metrics }) {
  if (!metrics) return null;

  return (
    <section className="metrics">
      <div>Workers: {metrics.workerCount}</div>
      <div>Queue: {metrics.queueSize}</div>
      <div>Running: {metrics.runningJobs}</div>
      <div>Total: {metrics.totalJobs}</div>
      <div>Completed: {metrics.completedJobs}</div>
    </section>
  );
}
