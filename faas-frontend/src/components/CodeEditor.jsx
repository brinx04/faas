export default function CodeEditor({ code, setCode, onRun, loading }) {
  return (
    <section>
      <h2>Code Editor</h2>

      <textarea
        rows="10"
        placeholder="Paste Java code here"
        value={code}
        onChange={(e) => setCode(e.target.value)}
      />

      <br />

      <button onClick={onRun} disabled={loading}>
        {loading ? "Running..." : "Run Function"}
      </button>
    </section>
  );
}
