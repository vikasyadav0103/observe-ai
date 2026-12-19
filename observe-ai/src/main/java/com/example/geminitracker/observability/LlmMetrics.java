package com.example.geminitracker.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Bounded-cardinality Track 4 LLM, RAG, and MCP metrics.
 * Never uses high-cardinality labels (user_id, session_id, prompt, trace_id).
 */
@Component
public class LlmMetrics {

    private final MeterRegistry meterRegistry;
    private final double usdToInrRate;

    public LlmMetrics(MeterRegistry meterRegistry,
                      @Value("${llm.usd-to-inr-rate:84.0}") double usdToInrRate) {
        this.meterRegistry = meterRegistry;
        this.usdToInrRate = usdToInrRate > 0 ? usdToInrRate : 84.0;
    }

    public double getUsdToInrRate() {
        return usdToInrRate;
    }

    public double usdToInr(double usd) {
        return usd * usdToInrRate;
    }

    public void recordLlmRequest(String endpoint,
                                 String model,
                                 String promptVersion,
                                 String status,
                                 String outcome,
                                 long durationMs,
                                 long ttftMs,
                                 int inputTokens,
                                 int outputTokens,
                                 double costUsd) {
        String safeEndpoint = boundEndpoint(endpoint);
        String safeModel = boundModel(model);
        String safeVersion = boundVersion(promptVersion);
        String safeStatus = boundLabel(status, "200");
        String safeOutcome = boundOutcome(outcome);

        Counter.builder("llm.requests")
                .description("LLM requests by endpoint, model, prompt_version, HTTP status, and semantic outcome")
                .tag("endpoint", safeEndpoint)
                .tag("model", safeModel)
                .tag("prompt_version", safeVersion)
                .tag("status", safeStatus)
                .tag("outcome", safeOutcome)
                .register(meterRegistry)
                .increment();

        Timer.builder("llm.request.duration")
                .description("End-to-end LLM request duration")
                .tag("endpoint", safeEndpoint)
                .tag("model", safeModel)
                .tag("prompt_version", safeVersion)
                .publishPercentileHistogram()
                .serviceLevelObjectives(
                        Duration.ofMillis(100),
                        Duration.ofMillis(250),
                        Duration.ofMillis(500),
                        Duration.ofSeconds(1),
                        Duration.ofMillis(1500),
                        Duration.ofSeconds(3),
                        Duration.ofSeconds(5))
                .register(meterRegistry)
                .record(durationMs, TimeUnit.MILLISECONDS);

        if (ttftMs >= 0) {
            Timer.builder("llm.ttft")
                    .description("Time to first token (TTFT)")
                    .tag("endpoint", safeEndpoint)
                    .tag("model", safeModel)
                    .tag("prompt_version", safeVersion)
                    .publishPercentileHistogram()
                    .serviceLevelObjectives(
                            Duration.ofMillis(50),
                            Duration.ofMillis(100),
                            Duration.ofMillis(250),
                            Duration.ofMillis(500),
                            Duration.ofSeconds(1),
                            Duration.ofSeconds(2))
                    .register(meterRegistry)
                    .record(ttftMs, TimeUnit.MILLISECONDS);
        }

        if (inputTokens > 0) {
            Counter.builder("llm.tokens")
                    .description("LLM tokens consumed")
                    .tag("model", safeModel)
                    .tag("token_type", "input")
                    .tag("prompt_version", safeVersion)
                    .register(meterRegistry)
                    .increment(inputTokens);
        }
        if (outputTokens > 0) {
            Counter.builder("llm.tokens")
                    .description("LLM tokens generated")
                    .tag("model", safeModel)
                    .tag("token_type", "output")
                    .tag("prompt_version", safeVersion)
                    .register(meterRegistry)
                    .increment(outputTokens);
        }
        if (costUsd > 0) {
            Counter.builder("llm.cost.usd")
                    .description("Estimated LLM cost in USD")
                    .tag("model", safeModel)
                    .tag("prompt_version", safeVersion)
                    .register(meterRegistry)
                    .increment(costUsd);

            Counter.builder("llm.cost.inr")
                    .description("Estimated LLM cost in INR")
                    .tag("model", safeModel)
                    .tag("prompt_version", safeVersion)
                    .register(meterRegistry)
                    .increment(usdToInr(costUsd));
        }
    }

    public void recordRetrieval(String promptVersion, double topScore, long durationMs, boolean poor) {
        String safeVersion = boundVersion(promptVersion);
        String outcome = poor ? "poor" : "good";

        DistributionSummary.builder("rag.retrieval.score")
                .description("Top similarity score for RAG retrieval")
                .tag("prompt_version", safeVersion)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .record(topScore);

        Counter.builder("rag.retrieval.requests")
                .description("RAG retrieval operations by outcome")
                .tag("prompt_version", safeVersion)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();

        Timer.builder("rag.retrieval.duration")
                .description("RAG retrieval latency")
                .tag("prompt_version", safeVersion)
                .publishPercentileHistogram()
                .register(meterRegistry)
                .record(durationMs, TimeUnit.MILLISECONDS);
    }

    public void recordMcpCall(String tool, String status, long durationMs, int retryCount) {
        String safeTool = boundTool(tool);
        String safeStatus = boundLabel(status, "unknown");

        Counter.builder("mcp.tool.calls")
                .description("Outbound MCP tool calls")
                .tag("tool", safeTool)
                .tag("status", safeStatus)
                .register(meterRegistry)
                .increment();

        if (retryCount > 0) {
            Counter.builder("mcp.tool.retries")
                    .description("MCP tool retry attempts")
                    .tag("tool", safeTool)
                    .register(meterRegistry)
                    .increment(retryCount);
        }

        Timer.builder("mcp.tool.duration")
                .description("Outbound MCP tool call latency")
                .tag("tool", safeTool)
                .publishPercentileHistogram()
                .register(meterRegistry)
                .record(durationMs, TimeUnit.MILLISECONDS);
    }

    private static String boundEndpoint(String endpoint) {
        if (endpoint == null) {
            return "other";
        }
        return switch (endpoint) {
            case "/ask", "/rag", "/agent", "/api/gemini/generate" -> endpoint;
            default -> "other";
        };
    }

    private static String boundVersion(String version) {
        return "v2".equalsIgnoreCase(version) ? "v2" : "v1";
    }

    private static String boundOutcome(String outcome) {
        if (outcome == null) {
            return "ok";
        }
        return switch (outcome) {
            case "ok", "silent_failure", "error" -> outcome;
            default -> "other";
        };
    }

    private static String boundTool(String tool) {
        if (tool == null) {
            return "other";
        }
        return switch (tool) {
            case "order_lookup", "refund_status", "policy_search", "ticket_create" -> tool;
            default -> "other";
        };
    }

    private static String boundModel(String model) {
        if (model == null || model.isBlank()) {
            return "unknown";
        }
        String normalized = model.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "gemini-3.5-flash-lite",
                 "gemini-3.5-flash",
                 "gemini-flash-latest",
                 "gemini-2.5-flash",
                 "gemini-2.5-flash-lite",
                 "gemini-2.5-pro",
                 "gemini-2.0-flash",
                 "gemini-2.0-flash-lite" -> normalized;
            default -> "other";
        };
    }

    private static String boundLabel(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return raw.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
