Observability Hackathon 2026 — Starter Repositories & Track Guide
Event: Observability Hackathon 2026 — Grafana & Friends Mumbai
Date: Saturday, 19 December 2026Event Portal: https://hackculture.io/hackathons/observability-hackathon-2026



Welcome hackers! Use this guide to clone your selected track repository, boot the local Docker Compose observability stack, and verify what your team must demonstrate at the judging table.

Important: Fork or work inside your team's own copy — do not open pull requests back to the grafanamumbai/* starter repositories. Repositories become accessible right at kickoff.


1. Quick Directory — All 4 Challenge Tracks
Track
Challenge Name
Starter Repository URL
Primary Stack & App UI
Track 1
Monsoon Meltdown: Observe, Diagnose, Resolve
https://github.com/grafanamumbai/LocalKart
8 microservices + OTel Collector, Prometheus, Loki, Tempo, Grafana, Pyroscope (http://localhost:8080)
Track 2
The Cost of Noise: Smarter Signals, Lower Bills
https://github.com/grafanamumbai/cost-of-noise
Fintech 3-service + KuberPay Checkout (http://localhost:8080), Grafana Alloy (:12345), Prometheus, Loki, Tempo, Grafana
Track 3
Mumbai Local Tracker: End-to-End Observability
https://github.com/grafanamumbai/mumbai-local-ticketing
5 FastAPI services + MySQL + Commuter UI (http://localhost:8080) + empty Grafana LGTM stack
Track 4
Observability for AI: Monitoring an LLM App
https://github.com/grafanamumbai/llm-observability-starter
Offline Customer Support FastAPI + MCP app (http://localhost:8000/docs) + Grafana otel-lgtm



2. Shared Rules & Prerequisites (All Tracks)
Laptop Environment: Designed for 8 GB – 16 GB laptops using Docker Desktop (or OrbStack) with Docker Compose — no Kubernetes cluster required.
Read PROBLEM_STATEMENT.md First: Inside every repository, PROBLEM_STATEMENT.md defines your exact 5 mandatory deliverables and anti-shortcut rules.
Grafana MCP (mcp-grafana) Required: Every track expects you to connect the official Grafana MCP server (https://github.com/grafana/mcp-grafana) to your local Grafana (http://localhost:3000) for live telemetry investigation during judging.
AI Coding Tools Allowed — Real Runtime Proof Required: Judges will inspect live Grafana dashboards, Unified Alerting rules, trace-log-metric correlation, cardinality & PII hygiene, and real-time incident diagnosis. Running docker compose up on an unmodified starter repo will not qualify.
Docker Proxy Tip: If your machine hits a TLS proxy certificate error while building images, run DOCKER_BUILDKIT=0 docker compose build before docker compose up -d.


3. Track-by-Track Quickstart & Deliverables
Track 1 — Monsoon Meltdown: Observe, Diagnose, Resolve (LocalKart)
Repository: https://github.com/grafanamumbai/LocalKart
Quickstart:

git clone https://github.com/grafanamumbai/LocalKart.git
cd LocalKart
docker compose --profile profiling up -d

Local Endpoints:
LocalKart Storefront: http://localhost:8080 (INR ₹ food & grocery checkout)
Grafana: http://localhost:3000 (admin / admin) — Prometheus, Loki & Tempo connected; zero pre-built dashboards
Pyroscope UI (--profile profiling): http://127.0.0.1:4040 (runtime pprof heap & CPU profiles)
Simulate Monsoon Surge: MONSOON_SURGE=1 USERS=25 RATE=3 docker compose --profile profiling up -d loadgenerator
What You Must Build & Prove:
Correlate Prometheus span metrics/exemplars, Tempo traces, Loki logs (trace_id), and Pyroscope runtime profiles to uncover hidden production faults (including silent business-logic bugs and resource leaks).
Define user-journey SLIs/SLOs and error budgets backed by Grafana dashboards.
Configure actionable, noise-free Grafana Unified Alerting rules.
Fix root-cause bugs in application code (src/), rebuild affected services, and prove Before vs. After recovery.
Wire mcp-grafana and diagnose a live fault at the judging table.


Track 2 — The Cost of Noise: Smarter Signals, Lower Bills (cost-of-noise)
Repository: https://github.com/grafanamumbai/cost-of-noise
Quickstart:

git clone https://github.com/grafanamumbai/cost-of-noise.git
cd cost-of-noise
cp .env.example .env
docker compose up --build -d

Local Endpoints:
KuberPay Checkout & Clearing UI: http://localhost:8080
Grafana: http://localhost:3000 (admin / admin) — inspect Alerting (Fintech-Noise) and Explore
Grafana Alloy UI & Graph: http://localhost:12345 (hot reload config: curl -X POST http://localhost:12345/-/reload)
Prometheus: http://localhost:9090
Fault Replay Self-Test: docker compose exec traffic-gen python -m services.traffic_gen.runner --replay-faults --duration 15
What You Must Build & Prove:
Eliminate high-cardinality metric explosions (user_id, tx_id, request_id, instance_ip) via Grafana Alloy / clean instrumentation while preserving accurate RED and INR business metrics.
Cut Loki log flood (DEBUG heartbeats, /health noise) and redact customer PII (emails, card last-4) before storage while retaining WARN/ERROR and audit logs.
Filter /health traces, derive metric-first RED series (otelcol.connector.spanmetrics with exemplars), and apply quality-aware tail_sampling in telemetry/alloy/config.alloy.
Silence duplicate/flapping legacy alerts and build symptom-based alerts (including HTTP 200 silent settlement mismatches).
Present Before vs. After savings dashboards in Grafana and survive live fault replay with zero blind spots via Grafana + mcp-grafana.


Track 3 — Mumbai Local Tracker: End-to-End Observability (mumbai-local-ticketing)
Repository: https://github.com/grafanamumbai/mumbai-local-ticketing
Quickstart:

git clone https://github.com/grafanamumbai/mumbai-local-ticketing.git
cd mumbai-local-ticketing
cp .env.example .env
docker compose up --build -d

Local Endpoints:
Commuter Web Storefront: http://localhost:8080 (Western, Central & Harbour lines, ₹35 fare, X-Correlation-Id inspector)
Grafana: http://localhost:3000 (anonymous local admin access; blank dashboards/alerts)
Service APIs (/docs): booking (:8001), seat (:8002), payment (:8003), notification (:8004), mock-gateway (:8005)
Traffic Simulator: python scripts/rush_hour_sim.py --mode rush --rps 3 --duration 20
What You Must Build & Prove:
Instrument all 5 uninstrumented FastAPI services + MySQL with OpenTelemetry (traceparent propagation + background expiry_job Span Links) and mask customer PII (customerEmail) before export.
Export bounded-cardinality Prometheus metrics (₹ at risk / failed-after-payment limbo states, 409/422/replay rates — never bookingId/seat_no/customerEmail labels) with working Exemplars (trace_id).
Ship OTLP logs to Loki correlated with Tempo traces and filter/sample /health noise cleanly in Collector.
Build Mumbai Local SRE dashboards and actionable Unified Alerting rules (paid-without-ticket alerts, gateway SLO burn, expiry spikes).
Connect mcp-grafana and diagnose live chaos at the judging table.


Track 4 — Observability for AI: Monitoring an LLM App (llm-observability-starter)
Repository: https://github.com/grafanamumbai/llm-observability-starter
Quickstart (100% Offline via LLM_MODE=mock):

git clone https://github.com/grafanamumbai/llm-observability-starter.git
cd llm-observability-starter
cp .env.example .env
docker compose up --build -d
uv run python demo/demo/traffic.py --requests 100 --interval 0.2

Local Endpoints:
Customer Support AI + MCP API Docs: http://localhost:8000/docs (/ask, /rag, /agent, /mcp/tools/*)
Grafana: http://localhost:3000 (admin / admin) — otel-lgtm stack (Prometheus, Tempo, Loki, Collector)
What You Must Build & Prove:
Instrument retrieval, prompt construction, LLM inference (gen_ai.* conventions), and outbound MCP HTTP tool calls across /rag and /agent with W3C traceparent so the full request renders as one connected Tempo trace.
Redact PII (emails, phone numbers, PAN IDs) before telemetry hits Tempo and Loki.
Export bounded-cardinality RED, TTFT/latency, token usage, estimated USD/INR cost, and prompt_version (v1 vs v2) metrics with Prometheus Exemplars (never user_id, session_id, prompt, or trace_id labels).
Configure quality-aware tail_sampling in docker/otel-lgtm/otelcol-config.yaml and alert on silent HTTP 200 failures, poor retrieval, MCP retry loops, and v2 prompt regressions.
Connect mcp-grafana (http://localhost:3000, admin / admin) for live fault investigation.


4. Judging Evaluation Overview (100 Marks)
Every track is evaluated out of 100 marks (5 track-specific criteria × 20 marks each) inside your selected track:

Instrumentation & Signal Collection (20) — Completeness, semantic conventions, and PII/telemetry hygiene.
Distributed Tracing / Correlation (20) — End-to-end trace waterfalls across service/tool boundaries + Loki log linking.
Metrics, Cardinality & Cost / Business SLIs (20) — Bounded labels, exemplars, business accuracy, or verified cost reductions.
Reliability, SLOs & Alerting (20) — Noise-free Grafana Unified Alerting catching hard failures and silent HTTP 200 bugs.
Grafana Dashboards & Live Demo (mcp-grafana) (20) — Clear visualization and real-time root-cause diagnosis during live chaos injection.

Good luck building — Happy Observing!
