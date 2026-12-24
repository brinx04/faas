import { useEffect, useState } from "react";
import { submitBatch, getJobs, getMetrics } from "./api/faasApi";
import MetricsPanel from "./components/MetricsPanel";
import JobStatus from "./components/JobStatus";
import "./App.css";

export default function App() {
  const [code, setCode] = useState(`public class Main {
  public static void main(String[] args) {
    System.out.println("Hello from FaaS");
  }
}`);
  const [count, setCount] = useState(1);
  const [problem, setProblem] = useState("");
  const [jobs, setJobs] = useState([]);
  const [metrics, setMetrics] = useState({});

  useEffect(() => {
    const poll = setInterval(async () => {
      setJobs(await getJobs());
      setMetrics(await getMetrics());
    }, 1500);

    return () => clearInterval(poll);
  }, []);

  const run = async () => {
    try {
      await submitBatch(code, count, 3);
      setProblem("");
    } catch (e) {
      setProblem(e.message);
    }
  };

  return (
    <div className="app">
      <header className="header">
        🚀 <span>FaaS Platform</span>
      </header>

      <MetricsPanel metrics={metrics} />

      <div className="editor-panel">
        <h2>Code Editor</h2>
        <textarea
          rows={12}
          value={code}
          onChange={(e) => setCode(e.target.value)}
        />

        <div className="run-controls">
          <input
            type="number"
            min="1"
            max="50"
            value={count}
            onChange={(e) => setCount(+e.target.value)}
          />
          <button onClick={run}>Run Batch</button>
        </div>
        {problem && <p role="alert">{problem}</p>}
      </div>

      <JobStatus jobs={jobs} />
    </div>
  );
}
