import { useEffect, useState } from "react";
import { cancelJob, getJobs, getKey, getMetrics, setKey, submitJob } from "./api/faasApi";
import MetricsPanel from "./components/MetricsPanel";
import JobStatus from "./components/JobStatus";
import "./App.css";

const POLL_MS = 1000;
const TIMEOUT_SECONDS = 3;

export default function App() {
  const [code, setCode] = useState(`public class Main {
  public static void main(String[] args) {
    System.out.println("Hello from FaaS");
  }
}`);
  const [key, updateKey] = useState(getKey);
  const [count, setCount] = useState(1);
  const [jobs, setJobs] = useState([]);
  const [metrics, setMetrics] = useState(null);
  const [connection, setConnection] = useState("");
  const [problem, setProblem] = useState("");

  useEffect(() => {
    let timer;
    let stopped = false;
    if (!key) return;
    // The next poll is planned only after this one ends, so slow answers never pile up.
    const poll = async () => {
      try {
        const [newJobs, newMetrics] = await Promise.all([getJobs(), getMetrics()]);
        if (stopped) return;
        setJobs(newJobs);
        setMetrics(newMetrics);
        setConnection("");
      } catch (e) {
        if (!stopped) setConnection(e.message);
      }
      if (!stopped) timer = setTimeout(poll, POLL_MS);
    };
    poll();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, [key]);

  const attempt = async (action) => {
    try {
      await action();
      setProblem("");
    } catch (e) {
      setProblem(e.message);
    }
  };

  const run = () =>
    attempt(() => Promise.all(Array.from({ length: count }, () => submitJob(code, TIMEOUT_SECONDS))));

  return (
    <div className="app">
      <header className="header">
        🚀 <span>FaaS Platform</span>
      </header>

      <label className="key">
        API key{" "}
        <input
          type="password"
          autoComplete="off"
          value={key}
          onChange={(e) => {
            setKey(e.target.value);
            updateKey(getKey());
          }}
        />
      </label>

      {key && connection && <p className="alert" role="alert">Not up to date: {connection}</p>}
      <MetricsPanel metrics={metrics} />

      <div className="editor-panel">
        <h2>Code Editor</h2>
        <textarea aria-label="Java code" rows={12} value={code} onChange={(e) => setCode(e.target.value)} />
        <div className="run-controls">
          <input
            type="number"
            aria-label="How many times to run it"
            min="1"
            max="50"
            value={count}
            onChange={(e) => setCount(Math.min(50, Math.max(1, Math.trunc(+e.target.value) || 1)))}
          />
          <button onClick={run} disabled={!key}>Run</button>
        </div>
        {problem && <p className="alert" role="alert">{problem}</p>}
      </div>

      <JobStatus jobs={jobs} onCancel={(id) => attempt(() => cancelJob(id))} />
    </div>
  );
}
