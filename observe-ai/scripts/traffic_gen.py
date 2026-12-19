#!/usr/bin/env python3
"""
Track 4 traffic generator (stdlib only, no pip packages required).
Generates /ask, /rag, and /agent requests across prompt_version v1 and v2,
including synthetic PII strings and occasional fault modes:
  - silent_failure (HTTP 200 empty response)
  - poor_retrieval (RAG score < 0.45)
  - retry_loop (MCP transient 503 retries)
  - v2_regression (slow v2 prompt latency spike)

Usage:
    python scripts/traffic_gen.py --requests 100 --interval 0.2
"""
import argparse
import json
import random
import time
import urllib.error
import urllib.request

ENDPOINTS = ["/ask", "/rag", "/agent"]

QUERIES = [
    "What is the status of my refund for order #ORD-4821?",
    "How long does express shipping take to Mumbai?",
    "Can I cancel my order before dispatch?",
    "Does the laptop include a 12-month warranty?",
    "Please escalate ticket for customer test.user@example.com phone +919876543210 PAN ABCDE1234F",
    "Check policy for refund on damaged electronics, contact rahul.k@demo.in",
]


def send_request(base_url: str, endpoint: str, query: str, prompt_version: str, simulate: str) -> dict:
    url = f"{base_url.rstrip('/')}{endpoint}"
    payload = json.dumps({
        "query": query,
        "prompt_version": prompt_version,
        "simulate": simulate,
    }).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=payload,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def choose_scenario(rng: random.Random) -> tuple[str, str, str]:
    endpoint = rng.choice(ENDPOINTS)
    prompt_version = "v2" if rng.random() < 0.35 else "v1"
    roll = rng.random()

    if endpoint == "/rag" and roll < 0.18:
        return endpoint, prompt_version, "poor_retrieval"
    if endpoint == "/agent" and roll < 0.20:
        return endpoint, prompt_version, "retry_loop"
    if prompt_version == "v2" and roll < 0.15:
        return endpoint, prompt_version, "v2_regression"
    if roll < 0.10:
        return endpoint, prompt_version, "silent_failure"
    return endpoint, prompt_version, "none"


def main() -> None:
    parser = argparse.ArgumentParser(description="Track 4 LLM Observability traffic generator")
    parser.add_argument("--base-url", default="http://localhost:8088", help="Backend base URL")
    parser.add_argument("--requests", type=int, default=60, help="Total number of requests")
    parser.add_argument("--interval", type=float, default=0.25, help="Delay between requests (seconds)")
    args = parser.parse_args()

    rng = random.Random(42)
    ok = 0
    silent = 0
    errors = 0

    for i in range(1, args.requests + 1):
        endpoint, version, simulate = choose_scenario(rng)
        query = rng.choice(QUERIES)
        try:
            data = send_request(args.base_url, endpoint, query, version, simulate)
            if data.get("silentFailure"):
                silent += 1
            else:
                ok += 1
            print(
                f"[{i:03d}/{args.requests}] {endpoint:6s} {version} sim={simulate:14s} "
                f"silent={str(data.get('silentFailure')):5s} latency={data.get('latencyMs')}ms "
                f"trace={data.get('traceId', '')[:16]}"
            )
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
            errors += 1
            print(f"[{i:03d}/{args.requests}] ERROR {endpoint} {version} sim={simulate}: {exc}")

        if i < args.requests and args.interval > 0:
            time.sleep(args.interval)

    print(f"\nDone: ok={ok}, silent_http_200={silent}, errors={errors}")


if __name__ == "__main__":
    main()
