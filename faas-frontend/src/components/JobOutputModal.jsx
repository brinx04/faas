export default function JobOutputModal({ job, onClose }) {
  if (!job) return null;

  return (
    <div className="modal-backdrop">
      <div className="modal">
        <h3>Job Output</h3>

        <h4>STDOUT</h4>
        <pre>{job.stdout || "(empty)"}</pre>

        <h4>STDERR</h4>
        <pre className="error">{job.stderr || "(empty)"}</pre>

        <button onClick={onClose}>Close</button>
      </div>
    </div>
  );
}
