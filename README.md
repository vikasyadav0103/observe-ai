# Gemini Token Cost Tracker

Spring Boot 3 (Java 17) + React application that calls the Google Gemini API, tracks token usage and cost per model, exposes metrics via Micrometer/Prometheus, exports OpenTelemetry traces to Tempo, ships logs to Loki, and visualises everything in a provisioned Grafana dashboard.

## Architecture

```
                     ┌─────────────────────┐
  Browser ──────────▶│  Frontend (React)   │  :3000  (nginx in Docker / CRA dev server locally)
     │               └─────────────────────┘
     │ fetch /api     (direct to backend :8088)
     ▼
┌─────────────────────┐   OTLP/HTTP traces   ┌─────────────────────┐
│  Backend            │─────────────────────▶│  OTel Collector     │ :4317 gRPC / :4318 HTTP / :9464 metrics
│  Spring Boot :8088  │                      └────┬───────────┬────┘
│  - Gemini client    │                           │           │
│  - token/cost metric│                      traces│      metrics/logs
└──────┬──────────────┘                           ▼           ▼
       │ /actuator/prometheus               ┌──────────┐   ┌─────────┐
       ▼                                   │  Tempo   │   │  Loki   │
┌──────────────┐                           │  :3200   │   │  :3100  │
│  Prometheus  │◀──────────────────────────└──────────┘   └────▲────┘
│    :9090     │                                               │ push
└──────┬───────┘                                         ┌─────┴────┐
       │                                                 │ Promtail │ tails /var/log/gemini/app.log
       │              ┌──────────────────┐               └─────▲────┘
       └─────────────▶│ Grafana  :3001   │◀────────────────────┘
                      │ (admin / admin)  │  datasources + dashboard auto-provisioned
                      └──────────────────┘
```

## Features

- **Gemini API integration** with JSON-safe prompting, real token counts from `usageMetadata`, and per-model pricing for cost estimation.
- **Multiple models** configurable via `.env` with UI dropdown, `GET /api/gemini/models` and `GET /api/gemini/models/available`.
- **Automatic model fallback**: when a model returns 404 (retired), 429, 5xx, or times out, the next configured/current model is tried automatically (up to `GEMINI_MAX_ATTEMPTS`).
- **Resilient networking**: configurable connect/request timeouts, optional corporate HTTP proxy, friendly 400/502/503/504 JSON errors.
- **Metrics** (Micrometer → Prometheus → Grafana).
- **Distributed tracing** (Micrometer Tracing + OpenTelemetry → OTel Collector → Tempo).
- **Centralised logs** (Logback file → Promtail → Loki).
- **React dashboard** with model picker, live statistics, response panel, and request history.
- **Failure tests** with JUnit 5, Mockito, and Spring Boot Test.

## Prerequisites

- **Java 17** and **Maven 3.9+** (for local backend run)
- **Node.js 18+** and **npm** (for local frontend run)
- **Docker Desktop** with Docker Compose v2 (for the full observability stack)
- A **Google Gemini API key** from https://aistudio.google.com/app/apikey

## Quick Start — Docker (recommended, full stack)

1. Create/update `D:\Grafana\.env` from `.env.example` and set your real key:

   ```powershell
   copy .env.example .env
   notepad .env
   ```

   Minimum required:
   ```env
   GOOGLE_API_KEY=your_real_key_here
   GEMINI_MODEL=gemini-3.5-flash-lite
   GEMINI_MODELS=gemini-3.5-flash-lite,gemini-3.5-flash,gemini-flash-latest,gemini-2.5-pro
   ```

2. Stop any locally running backend/frontend so ports `8088` and `3000` are free.

3. Build and start the stack:

   ```powershell
   docker compose up -d --build
   docker compose ps
   ```

4. URLs:

   | Service | URL | Notes |
   |---|---|---|
   | Frontend | http://localhost:3000 | React dashboard |
   | Backend API | http://localhost:8088 | e.g. `/api/gemini/generate?prompt=Hello` |
   | Prometheus | http://localhost:9090 | Targets at `/targets` |
   | Grafana | http://localhost:3001 | `admin` / `admin` |
   | Loki | http://localhost:3100 | Log store |
   | Tempo | http://localhost:3200 | Trace store |

5. Send a prompt in the UI, wait ~15–20s for scraping, then open Grafana:
   - Dashboard **Gemini Token Cost & API Performance** loads automatically as home.
   - **Explore → Loki** query `{job="gemini-backend"}` for logs.
   - **Explore → Tempo** search service `gemini-token-cost-tracker` for traces.

Useful Docker commands:

```powershell
docker compose logs -f backend       # follow backend logs
docker compose up -d --build backend # rebuild just the backend after code changes
docker compose down                  # stop everything (add -v to drop volumes)
```

## Quick Start — Local development

### Backend

```powershell
cd D:\Grafana
mvn spring-boot:run
```

Starts on **http://localhost:8088**. It reads `.env` via `spring.config.import: optional:file:.env[.properties]`.

### Frontend

```powershell
cd D:\Grafana\frontend
npm install
npm start
```

Opens **http://localhost:3000**. The frontend calls `http://localhost:8088` directly by default; override with `REACT_APP_API_URL`:

```powershell
$env:REACT_APP_API_URL="http://localhost:8088"
npm start
```

### Tests

```powershell
mvn test
```

## Configuration (`.env`)

| Variable | Default | Description |
|---|---|---|
| `GOOGLE_API_KEY` | _(required)_ | Gemini API key |
| `GEMINI_MODELS` | `gemini-3.5-flash-lite,gemini-3.5-flash,gemini-flash-latest,gemini-2.5-pro` | Comma-separated model list shown in UI/API |
| `GEMINI_MODEL` | `gemini-3.5-flash-lite` | Default model when no `model` param is passed |
| `GEMINI_CONNECT_TIMEOUT_SECONDS` | `10` | TCP connect timeout |
| `GEMINI_REQUEST_TIMEOUT_SECONDS` | `20` | Whole-request timeout |
| `GEMINI_FALLBACK_ENABLED` | `true` | Try next model on 404/429/5xx/timeout |
| `GEMINI_MAX_ATTEMPTS` | `3` | Max models tried per request |
| `GEMINI_PROXY_HOST` / `GEMINI_PROXY_PORT` | _(empty)_ | Optional corporate HTTP proxy |
| `HTTPS_PROXY` | _(empty)_ | Fallback proxy URL (`http://host:port`) if `GEMINI_PROXY_HOST` not set |
| `server.port` | `8088` | Backend HTTP port |
| `LOGGING_FILE_NAME` | _(unset locally)_ | In Docker set to `/var/log/gemini/app.log` for Promtail |
| `MANAGEMENT_OTLP_TRACING_ENDPOINT` | `http://localhost:4318/v1/traces` | OTLP/HTTP traces endpoint (Docker: `http://otel-collector:4318/v1/traces`) |

Notes:
- Spring Boot's OTLP tracing exporter uses **OTLP/HTTP**, so it targets collector port **4318** with `/v1/traces` (not gRPC 4317).
- Even if `GEMINI_MODELS` is missing or stale, the code merges in current fallback models and tries them automatically.

## API

### `GET /api/gemini/models`
Returns the configured/default models for the UI.

```json
{"defaultModel":"gemini-3.5-flash-lite","models":["gemini-3.5-flash-lite","gemini-3.5-flash","gemini-flash-latest","gemini-2.5-pro"]}
```

### `GET /api/gemini/models/available`
Calls Google's ListModels API with your key and returns which models actually support `generateContent`.

```json
{"configured":["..."],"available":["gemini-3.5-flash-lite","..."]}
```

### `GET /api/gemini/generate?prompt=Hello&model=gemini-3.5-flash-lite`
`model` is optional (default model used when omitted).

Success (HTTP 200):
```json
{
  "response": "Hello! How can I help you today?",
  "text": "Hello! How can I help you today?",
  "model": "gemini-3.5-flash-lite",
  "inputTokens": 2,
  "outputTokens": 9,
  "costUsd": 0.0000038,
  "latencyMs": 6596,
  "raw": "{...Gemini raw JSON...}"
}
```

Error responses are JSON `{"error": "..."}` with status:
- `400` unsupported model name
- `502` other upstream Gemini error
- `503` upstream unavailable / all fallback models failed / network failure
- `504` request timed out
- `500` unexpected error

### Actuator
- `GET /actuator/health`
- `GET /actuator/prometheus`

## Metrics

Exposed at `/actuator/prometheus`:

| Metric | Type | Labels | Description |
|---|---|---|---|
| `gemini_tokens_total` | counter | — | Total tokens (prompt + completion) |
| `gemini_tokens_prompt_total` | counter | — | Prompt tokens |
| `gemini_tokens_completion_total` | counter | — | Completion tokens |
| `gemini_cost_usd_total` | counter | — | Estimated total cost (USD) |
| `gemini_model_tokens_total` | counter | `model` | Tokens per model |
| `gemini_model_cost_usd_total` | counter | `model` | Cost per model |
| `gemini_model_requests_total` | counter | `model`, `status` (`success`/`error`/`timeout`/`connection_error`) | Requests per model & outcome |
| `gemini_api_latency_seconds` | timer | — | API latency (`_count`, `_sum`, `_max`) |
| `http_server_requests_seconds` | timer | Spring default | HTTP server metrics |

Pricing is approximate and defined in `GeminniCostService.MODEL_PRICING_PER_K` (USD per 1K tokens; fallback rates for unknown models).

## Grafana

Provisioned automatically from `grafana/provisioning/`:

- **Datasources**: `Prometheus` (uid `prometheus`, default), `Loki` (uid `loki`), `Tempo` (uid `tempo`, with trace→logs/metrics links).
- **Dashboard**: `grafana/dashboards/gemini-token-cost.json` (uid `gemini-token-cost`) with panels:
  - Total Tokens, Total Cost (USD), Total Model Requests, Avg API Latency
  - Tokens per Minute by Model
  - Requests per Minute by Model & Status
  - Cost Over Time (USD/min)
  - Average API Latency
  - Prompt Tokens, Completion Tokens

Grafana UI: http://localhost:3001 — credentials `admin` / `admin`. The dashboard is the default home dashboard.

## Failure testing

- `mvn test` runs:
  - `GeminiTrackerApplicationTests` — context load + token estimation check.
  - `GeminiFailureTests` — mocked success and mocked failure (500 with `Gemini API error`) using `@SpringBootTest` + `TestRestTemplate` + `@MockBean`.
- Runtime failure scenarios handled with JSON errors: missing key, invalid model (400), retired model (404 → auto-fallback), high demand (503 → auto-fallback, or 503 with per-model summary when all fail), rate limit (429 → fallback), timeout (504 or fallback), DNS/connection failure (503), OTLP collector down (logs retry warnings, API unaffected).

## Project structure

```
D:\Grafana
├── Dockerfile                          # backend multi-stage build (Maven -> JRE 17)
├── docker-compose.yml                  # backend, frontend, otel-collector, prometheus, loki, tempo, promtail, grafana
├── pom.xml                             # Spring Boot 3.2.4 BOM, Micrometer, OTel, tracing bridge, Resilience4j, tests
├── .env.example                        # sample configuration
├── otel/otel-collector-config.yaml     # OTLP receivers -> Tempo / Prometheus / Loki
├── prometheus/prometheus.yml           # scrapes backend:8088/actuator/prometheus + otel-collector:9464
├── tempo/tempo.yml                     # single-binary Tempo config
├── promtail/promtail-config.yml        # tails /var/log/gemini/*.log -> Loki
├── grafana/
│   ├── dashboards/gemini-token-cost.json
│   └── provisioning/{datasources,dashboards}/
├── frontend/
│   ├── Dockerfile                      # node build -> nginx (listens 80)
│   ├── nginx.conf
│   ├── package.json                    # react, react-dom, react-scripts 5.0.1
│   └── src/{App.jsx,App.css,index.js}
└── src/
    ├── main/java/com/example/geminitracker/
    │   ├── GeminiTrackerApplication.java
    │   ├── GeminiController.java
    │   ├── config/CorsConfig.java
    │   └── service/GeminniCostService.java
    ├── main/resources/application.yml
    └── test/java/com/example/geminitracker/
        ├── GeminiTrackerApplicationTests.java
        └── GeminiFailureTests.java
```

## Troubleshooting

| Symptom | Cause / Fix |
|---|---|
| `no main manifest attribute, in /app/app.jar` | Ensure `spring-boot-maven-plugin` has the `repackage` execution (configured in `pom.xml`), then rebuild: `docker compose up -d --build backend` |
| `Failed to export spans ... Connection reset` on `...:4317` | OTLP/HTTP exporter was pointed at gRPC port. Use `http://otel-collector:4318/v1/traces` (Docker) or `http://localhost:4318/v1/traces` (local) |
| `Gemini API error: GOOGLE_API_KEY not set` | `.env` missing or not passed to container; ensure `GOOGLE_API_KEY=...` in `D:\Grafana\.env` and re-run `docker compose up -d backend` |
| `HTTP 404 ... model ... no longer available` | Retired model name; call `/api/gemini/models/available` for valid names and update `GEMINI_MODELS` / `GEMINI_MODEL` |
| `HTTP 503 ... high demand` / timeouts | Model overloaded; fallback tries next model automatically. If all attempts fail, retry later or add/remove models in `GEMINI_MODELS` |
| All models time out / connection error | Network/VPN/proxy issue reaching `generativelanguage.googleapis.com`; configure `GEMINI_PROXY_HOST` + `GEMINI_PROXY_PORT` or JVM proxy args |
| `curl` hangs on port 8088 | Old process still running without timeouts; stop it (`Ctrl+C`) or kill Java (`Stop-Process -Name java -Force`) and restart |
| Port 3000 / 8088 already in use | Stop local `npm start` / `mvn spring-boot:run` before `docker compose up` |
| Grafana dashboard missing after start | Check `docker compose logs grafana` for provisioning errors; ensure dashboard JSON is valid |
| Frontend shows `Connection error` | Backend not reachable at the URL the frontend uses; verify http://localhost:8088/actuator/health and `REACT_APP_API_URL` |

## Security notes

- Never commit `.env` with a real `GOOGLE_API_KEY`. `.dockerignore` excludes `.env` from the backend image, and Compose reads it only for variable interpolation at runtime.
- Change Grafana's default admin password for non-local use; do not expose this demo stack to the public internet as-is.

## Track 4 — LLM Observability Architecture Upgrades

This project now implements the Track 4 observability requirements from `stdhackathonTrack4.md`:

### Updated Ports
| Service | URL |
|---|---|
| Grafana (with Unified Alerting + `mcp-grafana` target) | `http://localhost:3000` (`admin` / `admin`) |
| Frontend (React UI) | `http://localhost:3001` |
| Backend API (`/ask`, `/rag`, `/agent`, `/mcp/tools/*`, `/api/gemini/*`) | `http://localhost:8088` |
| Prometheus (with `--enable-feature=exemplar-storage`) | `http://localhost:9090` |
| Tempo | `http://localhost:3200` |
| Loki | `http://localhost:3100` |

### Key Capabilities Added
- **Offline Mock Mode (default):** `LLM_MODE=mock` runs 100% offline with zero external API calls. Set `LLM_MODE=live` with `GOOGLE_API_KEY` to call Gemini (`x-goog-api-key` header, never in the URL).
- **Connected RAG / Agent / MCP Pipeline:** `/ask`, `/rag`, and `/agent` emit `rag.retrieve` → `prompt.construct` → `mcp.client.<tool>` (outbound HTTP to `/mcp/tools/*` with W3C `traceparent`) → `llm.generate` (`gen_ai.*` attributes) as a single Tempo trace.
- **PII Redaction:** Emails, phone numbers, Indian PAN IDs, and API keys are masked in Java (`PiiRedactor`), OTel Collector (`transform/pii_redaction`), and Promtail before reaching Tempo or Loki.
- **Bounded Metrics + Exemplars:** Tracks RED, TTFT, tokens, USD & INR cost (`USD_TO_INR_RATE`), `prompt_version` (`v1` vs `v2`), RAG retrieval scores, and MCP retries with Prometheus OpenMetrics Exemplars (`SpanContextSupplier` + `exemplarTraceIdDestinations`).
- **Quality-Aware Tail Sampling & Spanmetrics:** `otel/otel-collector-config.yaml` derives unsampled RED `spanmetrics`, drops `/actuator/health` noise, keeps 100% of errors/silent-200/poor-retrieval/MCP-retry/v2/slow traces, and samples 20% of normal traces.
- **Unified Alerting:** Provisioned in `grafana/provisioning/alerting/track4-alerts.yml` (Silent HTTP 200 Failure, Poor RAG Retrieval, MCP Tool Retry Loop, Prompt v2 Latency Regression).
- **Correlated Logs:** `logback-spring.xml` writes single-line JSON logs with `trace_id` and `span_id`, linked bidirectionally with Tempo in Grafana.

### Quick Verification
```powershell
docker compose up --build -d
python scripts/traffic_gen.py --requests 80 --interval 0.2
```

### Grafana MCP (`mcp-grafana`)
Use [`mcp-grafana/mcp-config.example.json`](mcp-grafana/mcp-config.example.json) configured for `http://localhost:3000` (`admin` / `admin`) to investigate live metrics, logs, traces, and alerts during judging.
