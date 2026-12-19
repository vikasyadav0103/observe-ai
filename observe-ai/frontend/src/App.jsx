import React, { useEffect, useState } from 'react';
import './App.css';
import Track4DemoPage from './Track4DemoPage';

// Backend runs on 8088 by default; CORS is enabled on the backend for localhost origins.
// Override with REACT_APP_API_URL when starting the frontend if your backend uses another host/port.
const API_BASE = (process.env.REACT_APP_API_URL || 'http://localhost:8088').replace(/\/$/, '');

function App() {
  const [activePage, setActivePage] = useState('chat');
  const [prompt, setPrompt] = useState('');
  const [response, setResponse] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);
  const [models, setModels] = useState([]);
  const [modelsLoading, setModelsLoading] = useState(false);
  const [selectedModel, setSelectedModel] = useState('');
  const [lastModel, setLastModel] = useState('');
  const [stats, setStats] = useState({
    totalTokens: 0,
    totalCost: 0,
    avgLatency: 0,
    totalRequests: 0
  });
  const [history, setHistory] = useState([]);

  const loadModels = async () => {
    setModelsLoading(true);
    try {
      const res = await fetch(`${API_BASE}/api/gemini/models`);
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data = await res.json();
      const list = Array.isArray(data.models) ? data.models : [];
      setModels(list);
      setSelectedModel((current) => {
        if (current && list.includes(current)) return current;
        if (data.defaultModel && list.includes(data.defaultModel)) return data.defaultModel;
        return list[0] || '';
      });
    } catch {
      // Backend may not be running yet; keep current selection and let generate use the default
    } finally {
      setModelsLoading(false);
    }
  };

  useEffect(() => {
    loadModels();
  }, []);

  const handleChange = (e) => {
    setPrompt(e.target.value);
  };

  const handleGenerate = async () => {
    if (!prompt.trim() || loading) return;

    const submittedPrompt = prompt.trim();
    const submittedModel = selectedModel;
    setLoading(true);
    setError(null);
    const start = performance.now();

    try {
      const modelParam = submittedModel ? `&model=${encodeURIComponent(submittedModel)}` : '';
      const res = await fetch(
        `${API_BASE}/api/gemini/generate?prompt=${encodeURIComponent(submittedPrompt)}${modelParam}`
      );

      const rawText = await res.text();
      let data = {};
      try {
        data = rawText ? JSON.parse(rawText) : {};
      } catch {
        data = { error: rawText || `Request failed (HTTP ${res.status})` };
      }

      if (res.ok) {
        const inputTokens = data.inputTokens || 0;
        const outputTokens = data.outputTokens || 0;
        const costUsd = data.costUsd || 0;
        const latencyMs =
          data.latencyMs != null ? data.latencyMs : Math.round(performance.now() - start);
        const text = data.response || data.text || 'No response text';
        const usedModel = data.model || submittedModel || 'default';

        setResponse(text);
        setLastModel(usedModel);
        if (models.includes(usedModel) && selectedModel !== usedModel) {
          setSelectedModel(usedModel);
        }
        setStats((prev) => {
          const totalRequests = prev.totalRequests + 1;
          return {
            totalTokens: prev.totalTokens + inputTokens + outputTokens,
            totalCost: prev.totalCost + costUsd,
            avgLatency: (prev.avgLatency * prev.totalRequests + latencyMs) / totalRequests,
            totalRequests
          };
        });
        setHistory((prev) => [
          {
            id: Date.now(),
            prompt: submittedPrompt,
            response: text,
            model: usedModel,
            tokens: inputTokens + outputTokens,
            cost: costUsd,
            latency: latencyMs,
            timestamp: new Date().toISOString(),
            success: true
          },
          ...prev.slice(0, 9)
        ]);
        setPrompt('');
      } else {
        const message = data.error || data.message || `Request failed (HTTP ${res.status})`;
        setError(message);
        setHistory((prev) => [
          {
            id: Date.now(),
            prompt: submittedPrompt,
            model: submittedModel || 'default',
            tokens: 0,
            cost: 0,
            latency: Math.round(performance.now() - start),
            timestamp: new Date().toISOString(),
            success: false,
            error: message
          },
          ...prev.slice(0, 9)
        ]);
      }
    } catch (err) {
      const message = 'Connection error: ' + (err.message || 'Unknown error');
      setError(message);
      setHistory((prev) => [
        {
          id: Date.now(),
          prompt: submittedPrompt,
          model: submittedModel || 'default',
          tokens: 0,
          cost: 0,
          latency: Math.round(performance.now() - start),
          timestamp: new Date().toISOString(),
          success: false,
          error: message
        },
        ...prev.slice(0, 9)
      ]);
    } finally {
      setLoading(false);
    }
  };

  const clearPrompt = () => {
    setPrompt('');
    setResponse('');
    setError(null);
  };

  const formatUsd = (usd) => `$${(Number(usd) || 0).toFixed(6)}`;

  return (
    <div className="app">
      <header className="app-header">
        <div className="container header-inner">
          <div className="brand">
            <div className="brand-logo" aria-hidden="true">✦</div>
            <div>
              <h1 className="brand-title">Gemini Token Cost Tracker</h1>
              <p className="brand-subtitle">
                Spring Boot · OpenTelemetry · Prometheus · Grafana
              </p>
            </div>
          </div>
          <nav className="header-nav" aria-label="Workspace pages">
            <button
              type="button"
              className={`nav-tab ${activePage === 'chat' ? 'active' : ''}`}
              onClick={() => setActivePage('chat')}
            >
              Ask Gemini
            </button>
            <button
              type="button"
              className={`nav-tab ${activePage === 'demo' ? 'active' : ''}`}
              onClick={() => setActivePage('demo')}
            >
              Track 4 Demo Lab
            </button>
          </nav>
        </div>
      </header>

      <main className="container main">
        {activePage === 'demo' ? (
          <Track4DemoPage apiBase={API_BASE} />
        ) : (
          <>
        <section className="top-grid">
          <div className="card prompt-card">
            <div className="card-header">
              <h2 className="card-title">Ask Gemini</h2>
              <div className="model-picker">
                <label htmlFor="model" className="model-label">
                  Model
                </label>
                <select
                  id="model"
                  className="select-input"
                  value={selectedModel}
                  onChange={(e) => setSelectedModel(e.target.value)}
                  disabled={loading || modelsLoading || models.length === 0}
                >
                  {models.length === 0 ? (
                    <option value="">{modelsLoading ? 'Loading models…' : 'Default'}</option>
                  ) : (
                    models.map((m) => (
                      <option key={m} value={m}>
                        {m}
                      </option>
                    ))
                  )}
                </select>
                <button
                  type="button"
                  className="icon-btn"
                  onClick={loadModels}
                  disabled={loading || modelsLoading}
                  title="Reload available models from backend"
                  aria-label="Reload available models"
                >
                  ↻
                </button>
              </div>
            </div>

            <label htmlFor="prompt" className="field-label">
              Prompt
            </label>
            <textarea
              id="prompt"
              value={prompt}
              onChange={handleChange}
              rows={5}
              className="prompt-input"
              placeholder="Type your prompt here..."
              disabled={loading}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
                  handleGenerate();
                }
              }}
            />
            <div className="actions">
              <button
                onClick={handleGenerate}
                className="btn btn-primary"
                disabled={loading || !prompt.trim()}
              >
                {loading && <span className="spinner" aria-hidden="true" />}
                {loading ? 'Sending...' : 'Generate Response'}
              </button>
              <button onClick={clearPrompt} className="btn btn-secondary" disabled={loading}>
                Clear
              </button>
              <span className="hint">Ctrl + Enter to send</span>
            </div>
          </div>

          <div className="card stats-card">
            <h2 className="card-title">Statistics</h2>
            <div className="stats-grid">
              <div className="stat stat-tokens">
                <span className="stat-label">Total Tokens</span>
                <span className="stat-value">{stats.totalTokens.toLocaleString()}</span>
              </div>
              <div className="stat stat-cost">
                <span className="stat-label">Total Cost (USD)</span>
                <span className="stat-value">{formatUsd(stats.totalCost)}</span>
              </div>
              <div className="stat stat-latency">
                <span className="stat-label">Avg Latency</span>
                <span className="stat-value">
                  {stats.avgLatency ? Math.round(stats.avgLatency) + ' ms' : '—'}
                </span>
              </div>
              <div className="stat stat-requests">
                <span className="stat-label">Requests</span>
                <span className="stat-value">{stats.totalRequests}</span>
              </div>
            </div>
          </div>
        </section>

        <section className="card response-card">
          <div className="card-header">
            <h2 className="card-title">Response</h2>
            <div className="response-badges">
              {lastModel && !loading && response && (
                <span className="pill pill-model">{lastModel}</span>
              )}
              {loading && <span className="pill pill-loading">Generating…</span>}
            </div>
          </div>

          {error && (
            <div className="alert alert-error" role="alert">
              <strong>Request failed:</strong> {error}
            </div>
          )}

          {loading ? (
            <div className="response-skeleton" aria-hidden="true">
              <span />
              <span />
              <span />
            </div>
          ) : response ? (
            <p className="response-text">{response}</p>
          ) : (
            !error && (
              <p className="placeholder">Enter a prompt above and click “Generate Response”.</p>
            )
          )}
        </section>

        <section className="history-section">
          <div className="card-header">
            <h2 className="section-title">Request History</h2>
            {history.length > 0 && (
              <span className="muted small">{history.length} recent request(s)</span>
            )}
          </div>

          {history.length === 0 ? (
            <div className="empty-state">No requests yet. Your recent prompts will appear here.</div>
          ) : (
            <div className="history-list">
              {history.map((entry) => (
                <div
                  key={entry.id}
                  className={`history-item ${entry.success ? 'is-success' : 'is-failed'}`}
                >
                  <div className="history-top">
                    <span className="history-time">
                      {new Date(entry.timestamp).toLocaleTimeString()}
                    </span>
                    <div className="history-badges">
                      <span className="pill pill-model subtle">{entry.model}</span>
                      <span className={`status-dot ${entry.success ? 'ok' : 'fail'}`}>
                        {entry.success ? '✓ Success' : '✗ Failed'}
                      </span>
                    </div>
                  </div>
                  <p className="history-prompt">
                    {entry.prompt.length > 120
                      ? entry.prompt.slice(0, 120) + '…'
                      : entry.prompt}
                  </p>
                  {entry.success ? (
                    <div className="history-meta">
                      <span>{entry.tokens.toLocaleString()} tokens</span>
                      <span>{formatUsd(entry.cost)}</span>
                      <span>{entry.latency} ms</span>
                    </div>
                  ) : (
                    <p className="history-error">{entry.error}</p>
                  )}
                </div>
              ))}
            </div>
          )}
        </section>
          </>
        )}
      </main>

      <footer className="app-footer">
        <div className="container">
          Metrics exposed at <code>/actuator/prometheus</code>
        </div>
      </footer>
    </div>
  );
}

export default App;
