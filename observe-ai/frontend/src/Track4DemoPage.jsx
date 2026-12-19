import React, { useState } from 'react';

const PRESET_SCENARIOS = [
  {
    id: 'ask-ok',
    label: '1. Normal /ask (v1)',
    endpoint: '/ask',
    promptVersion: 'v1',
    simulate: 'none',
    query: 'How long does express shipping take to Mumbai?',
    expectCheck: (d) => !d.silentFailure && Boolean(d.traceId)
  },
  {
    id: 'rag-v2',
    label: '2. RAG /rag (v2)',
    endpoint: '/rag',
    promptVersion: 'v2',
    simulate: 'none',
    query: 'What is the refund timeline for orders?',
    expectCheck: (d) => Array.isArray(d.retrievedDocs) && d.retrievedDocs.length > 0 && !d.poorRetrieval
  },
  {
    id: 'pii-redact',
    label: '3. PII Redaction (/agent)',
    endpoint: '/agent',
    promptVersion: 'v2',
    simulate: 'none',
    query: 'Escalate ticket for srmahajan2105@gmail.com phone 9975043172 PAN ABCDE1234F',
    expectCheck: (d) =>
      d.piiDetectedAndRedacted === true &&
      !String(d.queryRedacted || '').includes('srmahajan2105@gmail.com') &&
      !String(d.queryRedacted || '').includes('9975043172') &&
      !String(d.queryRedacted || '').includes('ABCDE1234F')
  },
  {
    id: 'silent-200',
    label: '4. Silent HTTP 200 Failure',
    endpoint: '/ask',
    promptVersion: 'v1',
    simulate: 'silent_failure',
    query: 'Hello support, check my order',
    expectCheck: (d) => d.silentFailure === true
  },
  {
    id: 'poor-rag',
    label: '5. Poor RAG Retrieval (<0.45)',
    endpoint: '/rag',
    promptVersion: 'v2',
    simulate: 'poor_retrieval',
    query: 'Tell me about quantum teleportation',
    expectCheck: (d) => d.poorRetrieval === true && d.silentFailure === true
  },
  {
    id: 'mcp-retry',
    label: '6. MCP Retry Loop (503 -> OK)',
    endpoint: '/agent',
    promptVersion: 'v1',
    simulate: 'retry_loop',
    query: 'Check my refund status',
    expectCheck: (d) => Number(d.mcpRetries) >= 1
  },
  {
    id: 'v2-regress',
    label: '7. Prompt v2 Latency Regression',
    endpoint: '/ask',
    promptVersion: 'v2',
    simulate: 'v2_regression',
    query: 'Summarize warranty policy for electronics',
    expectCheck: (d) => Number(d.latencyMs) >= 1500
  }
];

function Track4DemoPage({ apiBase }) {
  const [endpoint, setEndpoint] = useState('/agent');
  const [promptVersion, setPromptVersion] = useState('v2');
  const [simulate, setSimulate] = useState('none');
  const [query, setQuery] = useState(
    'Check refund status for srmahajan2105@gmail.com phone 9975043172 PAN ABCDE1234F'
  );
  const [running, setRunning] = useState(false);
  const [suiteRunning, setSuiteRunning] = useState(false);
  const [latestResult, setLatestResult] = useState(null);
  const [results, setResults] = useState([]);
  const [copiedTrace, setCopiedTrace] = useState('');
  const [error, setError] = useState(null);

  const executeCall = async (cfg) => {
    const res = await fetch(`${apiBase}${cfg.endpoint}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        query: cfg.query,
        prompt_version: cfg.promptVersion,
        simulate: cfg.simulate
      })
    });
    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.error || `HTTP ${res.status}`);
    }
    return data;
  };

  const handleRunSingle = async (e) => {
    if (e) e.preventDefault();
    if (!query.trim() || running || suiteRunning) return;
    setRunning(true);
    setError(null);
    try {
      const data = await executeCall({ endpoint, promptVersion, simulate, query: query.trim() });
      const entry = {
        id: Date.now(),
        label: `Custom ${endpoint}`,
        passed: true,
        ...data
      };
      setLatestResult(entry);
      setResults((prev) => [entry, ...prev.slice(0, 19)]);
    } catch (err) {
      setError(err.message || 'Request failed');
    } finally {
      setRunning(false);
    }
  };

  const handleRunPreset = async (scenario) => {
    if (running || suiteRunning) return;
    setEndpoint(scenario.endpoint);
    setPromptVersion(scenario.promptVersion);
    setSimulate(scenario.simulate);
    setQuery(scenario.query);
    setRunning(true);
    setError(null);
    try {
      const data = await executeCall(scenario);
      const entry = {
        id: Date.now(),
        label: scenario.label,
        passed: scenario.expectCheck(data),
        ...data
      };
      setLatestResult(entry);
      setResults((prev) => [entry, ...prev.slice(0, 19)]);
    } catch (err) {
      setError(err.message || 'Request failed');
    } finally {
      setRunning(false);
    }
  };

  const handleRunFullSuite = async () => {
    if (running || suiteRunning) return;
    setSuiteRunning(true);
    setError(null);
    for (const scenario of PRESET_SCENARIOS) {
      try {
        const data = await executeCall(scenario);
        const entry = {
          id: Date.now() + Math.random(),
          label: scenario.label,
          passed: scenario.expectCheck(data),
          ...data
        };
        setLatestResult(entry);
        setResults((prev) => [entry, ...prev.slice(0, 19)]);
      } catch (err) {
        setResults((prev) => [
          {
            id: Date.now() + Math.random(),
            label: scenario.label,
            passed: false,
            endpoint: scenario.endpoint,
            promptVersion: scenario.promptVersion,
            error: err.message
          },
          ...prev.slice(0, 19)
        ]);
      }
    }
    setSuiteRunning(false);
  };

  const copyTraceId = (traceId) => {
    if (!traceId) return;
    navigator.clipboard?.writeText(traceId);
    setCopiedTrace(traceId);
    setTimeout(() => setCopiedTrace(''), 1800);
  };

  return (
    <div className="demo-lab">
      <section className="card demo-banner">
        <div className="demo-banner-top">
          <div>
            <h2 className="card-title">Track 4 — Live Observability Demo Lab</h2>
            <p className="muted small">
              Trigger every Track 4 scenario (/ask, /rag, /agent, PII redaction, silent HTTP 200,
              poor retrieval, MCP retry loops, v2 regression) and copy Trace IDs straight to Grafana.
            </p>
          </div>
          <div className="demo-actions-top">
            <button
              type="button"
              className="btn btn-primary"
              onClick={handleRunFullSuite}
              disabled={running || suiteRunning}
            >
              {suiteRunning ? 'Running 7 Scenarios…' : '▶ Run Full Track 4 Demo Suite'}
            </button>
          </div>
        </div>

        <div className="quick-links">
          <a href="http://localhost:3000" target="_blank" rel="noreferrer" className="link-chip">
            Grafana Dashboard (:3000)
          </a>
          <a
            href="http://localhost:3000/explore"
            target="_blank"
            rel="noreferrer"
            className="link-chip"
          >
            Grafana Explore (Tempo / Loki)
          </a>
          <a
            href="http://localhost:3000/alerting/list"
            target="_blank"
            rel="noreferrer"
            className="link-chip"
          >
            Unified Alerting
          </a>
          <a href={`${apiBase}/docs`} target="_blank" rel="noreferrer" className="link-chip">
            API Swagger (/docs)
          </a>
          <a href="http://localhost:9090" target="_blank" rel="noreferrer" className="link-chip">
            Prometheus (:9090)
          </a>
        </div>
      </section>

      <section className="demo-grid">
        <div className="card">
          <h3 className="card-title">One-Click Track 4 Scenarios</h3>
          <div className="preset-list">
            {PRESET_SCENARIOS.map((s) => (
              <button
                key={s.id}
                type="button"
                className="preset-btn"
                onClick={() => handleRunPreset(s)}
                disabled={running || suiteRunning}
              >
                <span>{s.label}</span>
                <span className="pill subtle">{s.endpoint}</span>
              </button>
            ))}
          </div>
        </div>

        <form className="card" onSubmit={handleRunSingle}>
          <h3 className="card-title">Custom Request Runner</h3>
          <div className="runner-controls">
            <div>
              <label className="field-label" htmlFor="demo-endpoint">
                Endpoint
              </label>
              <select
                id="demo-endpoint"
                className="select-input full"
                value={endpoint}
                onChange={(e) => setEndpoint(e.target.value)}
              >
                <option value="/ask">/ask (LLM only)</option>
                <option value="/rag">/rag (Retrieval + LLM)</option>
                <option value="/agent">/agent (RAG + MCP + LLM)</option>
              </select>
            </div>
            <div>
              <label className="field-label" htmlFor="demo-version">
                Prompt Version
              </label>
              <select
                id="demo-version"
                className="select-input full"
                value={promptVersion}
                onChange={(e) => setPromptVersion(e.target.value)}
              >
                <option value="v1">v1 (baseline)</option>
                <option value="v2">v2 (canary)</option>
              </select>
            </div>
            <div>
              <label className="field-label" htmlFor="demo-sim">
                Fault Simulation
              </label>
              <select
                id="demo-sim"
                className="select-input full"
                value={simulate}
                onChange={(e) => setSimulate(e.target.value)}
              >
                <option value="none">none (healthy)</option>
                <option value="silent_failure">silent_failure (HTTP 200 empty)</option>
                <option value="poor_retrieval">poor_retrieval (score &lt; 0.45)</option>
                <option value="retry_loop">retry_loop (MCP 503 retries)</option>
                <option value="v2_regression">v2_regression (slow latency)</option>
              </select>
            </div>
          </div>

          <label className="field-label" htmlFor="demo-query" style={{ marginTop: 14 }}>
            Customer Query (include email/phone/PAN to prove redaction)
          </label>
          <textarea
            id="demo-query"
            className="prompt-input"
            rows={3}
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />

          <div className="actions">
            <button
              type="submit"
              className="btn btn-primary"
              disabled={running || suiteRunning || !query.trim()}
            >
              {running ? 'Sending…' : `Send POST ${endpoint}`}
            </button>
          </div>
          {error && (
            <div className="alert alert-error" style={{ marginTop: 12 }}>
              {error}
            </div>
          )}
        </form>
      </section>

      {latestResult && (
        <section className="card">
          <div className="card-header">
            <h3 className="card-title">Latest Telemetry Result — {latestResult.label}</h3>
            <div className="response-badges">
              {latestResult.traceId && (
                <button
                  type="button"
                  className="pill pill-trace"
                  onClick={() => copyTraceId(latestResult.traceId)}
                  title="Click to copy Trace ID for Tempo / Loki"
                >
                  {copiedTrace === latestResult.traceId
                    ? '✓ Copied Trace ID'
                    : `trace: ${latestResult.traceId}`}
                </button>
              )}
              <span className={`pill ${latestResult.silentFailure ? 'pill-warn' : 'pill-model'}`}>
                {latestResult.silentFailure ? 'Silent HTTP 200 Failure' : 'Healthy HTTP 200'}
              </span>
            </div>
          </div>

          <div className="telemetry-kv-grid">
            <div className="kv-box">
              <span className="stat-label">Latency / TTFT</span>
              <strong>
                {latestResult.latencyMs} ms / {latestResult.ttftMs} ms
              </strong>
            </div>
            <div className="kv-box">
              <span className="stat-label">Tokens (In / Out)</span>
              <strong>
                {latestResult.inputTokens} / {latestResult.outputTokens}
              </strong>
            </div>
            <div className="kv-box">
              <span className="stat-label">Cost (USD / INR)</span>
              <strong>
                ${Number(latestResult.costUsd || 0).toFixed(6)} / ₹
                {Number(latestResult.costInr || 0).toFixed(4)}
              </strong>
            </div>
            <div className="kv-box">
              <span className="stat-label">PII Redacted</span>
              <strong>{latestResult.piiDetectedAndRedacted ? 'Yes (Masked)' : 'No PII'}</strong>
            </div>
            {latestResult.retrievalTopScore !== undefined && (
              <div className="kv-box">
                <span className="stat-label">RAG Top Score</span>
                <strong>
                  {latestResult.retrievalTopScore}{' '}
                  {latestResult.poorRetrieval ? '(POOR)' : '(GOOD)'}
                </strong>
              </div>
            )}
            {latestResult.mcpRetries !== undefined && (
              <div className="kv-box">
                <span className="stat-label">MCP Retries</span>
                <strong>{latestResult.mcpRetries}</strong>
              </div>
            )}
          </div>

          <p className="muted small" style={{ marginTop: 12 }}>
            <strong>Redacted Query:</strong> <code>{latestResult.queryRedacted}</code>
          </p>
          <p className="response-text" style={{ marginTop: 8 }}>
            {latestResult.answer || '(empty response — silent HTTP 200 failure)'}
          </p>
        </section>
      )}

      <section className="card">
        <div className="card-header">
          <h3 className="card-title">Demo Run Log ({results.length})</h3>
          {results.length > 0 && (
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => setResults([])}
              style={{ padding: '6px 12px', fontSize: '0.8rem' }}
            >
              Clear Log
            </button>
          )}
        </div>
        {results.length === 0 ? (
          <p className="muted small">
            Click <strong>Run Full Track 4 Demo Suite</strong> or any preset scenario above to
            populate live demo evidence.
          </p>
        ) : (
          <div className="demo-table-wrap">
            <table className="demo-table">
              <thead>
                <tr>
                  <th>Scenario</th>
                  <th>Endpoint</th>
                  <th>Ver</th>
                  <th>Status</th>
                  <th>Latency</th>
                  <th>Cost (INR)</th>
                  <th>Trace ID (click to copy)</th>
                </tr>
              </thead>
              <tbody>
                {results.map((r) => (
                  <tr key={r.id}>
                    <td>{r.label}</td>
                    <td>
                      <code>{r.endpoint}</code>
                    </td>
                    <td>{r.promptVersion}</td>
                    <td>
                      <span className={`status-dot ${r.passed ? 'ok' : 'fail'}`}>
                        {r.passed ? '✓ Verified' : '✗ Check'}
                      </span>
                    </td>
                    <td>{r.latencyMs != null ? `${r.latencyMs} ms` : '—'}</td>
                    <td>{r.costInr != null ? `₹${Number(r.costInr).toFixed(4)}` : '—'}</td>
                    <td>
                      {r.traceId ? (
                        <button
                          type="button"
                          className="trace-copy-btn"
                          onClick={() => copyTraceId(r.traceId)}
                        >
                          {copiedTrace === r.traceId ? 'Copied!' : r.traceId.slice(0, 16)}
                        </button>
                      ) : (
                        '—'
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}

export default Track4DemoPage;
