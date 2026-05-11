import { useState } from "react";

export default function CodeEditor({ onRun }) {
  const [code, setCode] = useState(`public class Main {
  public static void main(String[] args) {
    System.out.println("Hello from FaaS");
  }
}`);
  const [count, setCount] = useState(1);
  const [loading, setLoading] = useState(false);

  const submit = async () => {
    setLoading(true);
    await onRun(code, count);
    setLoading(false);
  };

  return (
    <section>
      <h2>Code Editor</h2>
      <textarea
        rows={10}
        value={code}
        onChange={(e) => setCode(e.target.value)}
      />
      <div style={{ marginTop: 12 }}>
        <input
          type="number"
          min="1"
          max="50"
          value={count}
          onChange={(e) => setCount(e.target.value)}
        />
        <button onClick={submit} disabled={loading}>
          {loading ? "Submitting…" : "Run Batch"}
        </button>
      </div>
    </section>
  );
}
