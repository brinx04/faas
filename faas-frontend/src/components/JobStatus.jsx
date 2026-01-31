export default function JobStatus({ job }) {
  if (!job) return null;

  return (
    <section>
      <h2>Job Status</h2>

      <p><strong>Job ID:</strong> {job.jobId}</p>
      <p><strong>Status:</strong> {job.status}</p>

      <pre>{job.result}</pre>
    </section>
  );
}
