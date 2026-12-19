package com.example.geminitracker.service;

import com.example.geminitracker.observability.LlmMetrics;
import com.example.geminitracker.observability.PiiRedactor;
import com.example.geminitracker.observability.TraceSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Track 4 Customer Support AI pipeline supporting both offline LLM_MODE=mock
 * and live Gemini API execution (LLM_MODE=live).
 *
 * Emits connected OpenTelemetry spans across:
 *   rag.retrieve -> prompt.construct -> mcp.tool.<name> (with W3C traceparent) -> llm.generate (gen_ai.*)
 */
@Service
public class SupportAiService {

    private static final Logger log = LoggerFactory.getLogger(SupportAiService.class);

    private static final double POOR_RETRIEVAL_THRESHOLD = 0.45;
    private static final int MAX_MCP_RETRIES = 3;

    private static final List<KbDoc> KNOWLEDGE_BASE = List.of(
            new KbDoc("kb-refund", "refunds", "Refunds are processed within 5-7 business days to the original payment method. Orders above INR 5000 require manager approval."),
            new KbDoc("kb-shipping", "shipping", "Standard delivery takes 3-5 business days across India. Express delivery arrives within 24 hours in metro cities."),
            new KbDoc("kb-cancel", "cancel", "Orders can be cancelled before dispatch from the Orders page with zero cancellation fee."),
            new KbDoc("kb-warranty", "warranty", "Electronics include a 12-month manufacturer warranty covering defects. Physical damage is excluded."),
            new KbDoc("kb-account", "account", "Password resets and MFA updates are handled under Account Security. Never share PAN or phone numbers in support chat.")
    );

    private final GeminniCostService geminiCostService;
    private final LlmMetrics llmMetrics;
    private final TraceSupport traceSupport;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String llmMode;
    private final String serverPort;
    private final String apiKey;

    public SupportAiService(GeminniCostService geminiCostService,
                            LlmMetrics llmMetrics,
                            TraceSupport traceSupport,
                            ObjectMapper objectMapper,
                            @Value("${llm.mode:mock}") String llmMode,
                            @Value("${server.port:8088}") String serverPort,
                            @Value("${GOOGLE_API_KEY:}") String apiKey) {
        this.geminiCostService = geminiCostService;
        this.llmMetrics = llmMetrics;
        this.traceSupport = traceSupport;
        this.objectMapper = objectMapper;
        this.llmMode = (llmMode == null || llmMode.isBlank()) ? "mock" : llmMode.trim().toLowerCase(Locale.ROOT);
        this.serverPort = (serverPort == null || serverPort.isBlank()) ? "8088" : serverPort.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        log.info("SupportAiService initialized: llmMode={}, mcpLoopbackPort={}", this.llmMode, this.serverPort);
    }

    public String getLlmMode() {
        return llmMode;
    }

    public Map<String, Object> ask(String query, String model, String promptVersion, String simulate) {
        return runPipeline("/ask", query, model, promptVersion, simulate, false, false);
    }

    public Map<String, Object> rag(String query, String model, String promptVersion, String simulate) {
        return runPipeline("/rag", query, model, promptVersion, simulate, true, false);
    }

    public Map<String, Object> agent(String query, String model, String promptVersion, String simulate) {
        return runPipeline("/agent", query, model, promptVersion, simulate, true, true);
    }

    private Map<String, Object> runPipeline(String endpoint,
                                            String rawQuery,
                                            String requestedModel,
                                            String rawVersion,
                                            String rawSimulate,
                                            boolean useRag,
                                            boolean useMcp) {
        long requestStartNs = System.nanoTime();
        String query = rawQuery == null ? "" : rawQuery.trim();
        String safeQuery = PiiRedactor.redact(query);
        String promptVersion = "v2".equalsIgnoreCase(rawVersion) ? "v2" : "v1";
        String simulate = (rawSimulate == null || rawSimulate.isBlank()) ? "none" : rawSimulate.trim().toLowerCase(Locale.ROOT);
        String model = (requestedModel == null || requestedModel.isBlank())
                ? geminiCostService.getDefaultModel() : requestedModel.trim();
        boolean piiDetected = PiiRedactor.containsPii(query);

        log.info("AI request received endpoint={} prompt_version={} model={} mode={} simulate={} pii_redacted={} query=\"{}\"",
                endpoint, promptVersion, model, llmMode, simulate, piiDetected, safeQuery);

        List<Map<String, Object>> retrievedDocs = List.of();
        double topScore = 1.0;
        boolean poorRetrieval = false;

        if (useRag) {
            RetrievalResult retrieval = retrieveDocuments(safeQuery, promptVersion, simulate);
            retrievedDocs = retrieval.docs();
            topScore = retrieval.topScore();
            poorRetrieval = retrieval.poor();
        }

        List<Map<String, Object>> toolResults = List.of();
        int totalRetries = 0;
        if (useMcp) {
            String toolName = selectTool(safeQuery);
            McpResult mcpResult = callMcpToolWithRetry(toolName, safeQuery, simulate);
            toolResults = List.of(mcpResult.payload());
            totalRetries = mcpResult.retryCount();
        }

        String constructedPrompt = constructPrompt(safeQuery, promptVersion, retrievedDocs, toolResults);
        LlmCallResult llmResult = callLlm(endpoint, constructedPrompt, model, promptVersion, simulate, poorRetrieval);

        long totalLatencyMs = (System.nanoTime() - requestStartNs) / 1_000_000L;
        String outcome = llmResult.silentFailure() ? "silent_failure" : "ok";

        llmMetrics.recordLlmRequest(
                endpoint,
                llmResult.model(),
                promptVersion,
                "200",
                outcome,
                totalLatencyMs,
                llmResult.ttftMs(),
                llmResult.inputTokens(),
                llmResult.outputTokens(),
                llmResult.costUsd()
        );

        double costInr = llmMetrics.usdToInr(llmResult.costUsd());
        String traceId = traceSupport.currentTraceId();

        if (llmResult.silentFailure()) {
            log.warn("Silent HTTP 200 failure detected endpoint={} prompt_version={} model={} trace_id={} reason=\"{}\"",
                    endpoint, promptVersion, llmResult.model(), traceId, llmResult.failureReason());
        } else {
            log.info("AI request completed endpoint={} prompt_version={} model={} outcome={} latency_ms={} ttft_ms={} tokens_in={} tokens_out={} cost_usd={} cost_inr={} trace_id={}",
                    endpoint, promptVersion, llmResult.model(), outcome, totalLatencyMs, llmResult.ttftMs(),
                    llmResult.inputTokens(), llmResult.outputTokens(),
                    String.format(Locale.ROOT, "%.6f", llmResult.costUsd()),
                    String.format(Locale.ROOT, "%.4f", costInr),
                    traceId);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("endpoint", endpoint);
        response.put("mode", llmResult.mode());
        response.put("model", llmResult.model());
        response.put("promptVersion", promptVersion);
        response.put("answer", llmResult.text());
        response.put("queryRedacted", safeQuery);
        response.put("piiDetectedAndRedacted", piiDetected);
        response.put("silentFailure", llmResult.silentFailure());
        if (llmResult.failureReason() != null) {
            response.put("failureReason", llmResult.failureReason());
        }
        response.put("inputTokens", llmResult.inputTokens());
        response.put("outputTokens", llmResult.outputTokens());
        response.put("costUsd", llmResult.costUsd());
        response.put("costInr", costInr);
        response.put("ttftMs", llmResult.ttftMs());
        response.put("latencyMs", totalLatencyMs);
        response.put("traceId", traceId);
        if (useRag) {
            response.put("retrievalTopScore", topScore);
            response.put("poorRetrieval", poorRetrieval);
            response.put("retrievedDocs", retrievedDocs);
        }
        if (useMcp) {
            response.put("mcpRetries", totalRetries);
            response.put("toolResults", toolResults);
        }
        return response;
    }

    private RetrievalResult retrieveDocuments(String safeQuery, String promptVersion, String simulate) {
        long startNs = System.nanoTime();
        Span span = traceSupport.startSpan("rag.retrieve");
        try (Tracer.SpanInScope ignored = traceSupport.withSpan(span)) {
            boolean forcePoor = "poor_retrieval".equals(simulate);
            String lower = safeQuery.toLowerCase(Locale.ROOT);
            List<Map<String, Object>> scored = new ArrayList<>();
            double best = 0.0;

            for (KbDoc doc : KNOWLEDGE_BASE) {
                double score = scoreDoc(lower, doc);
                if (forcePoor) {
                    score = 0.18 + ThreadLocalRandom.current().nextDouble(0.0, 0.14);
                }
                if (score > best) {
                    best = score;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", doc.id());
                item.put("topic", doc.topic());
                item.put("score", round3(score));
                item.put("snippet", doc.content());
                scored.add(item);
            }

            scored.sort((a, b) -> Double.compare((double) b.get("score"), (double) a.get("score")));
            List<Map<String, Object>> topDocs = scored.subList(0, Math.min(2, scored.size()));
            double topScore = round3(best);
            boolean poor = topScore < POOR_RETRIEVAL_THRESHOLD;

            sleepQuietly(forcePoor ? 95 : 25 + ThreadLocalRandom.current().nextInt(35));
            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;

            traceSupport.tag(span, "rag.top_score", topScore);
            traceSupport.tag(span, "rag.docs_returned", topDocs.size());
            traceSupport.tag(span, "rag.poor_retrieval", poor);
            traceSupport.tag(span, "gen_ai.prompt.version", promptVersion);

            llmMetrics.recordRetrieval(promptVersion, topScore, durationMs, poor);

            if (poor) {
                log.warn("Poor RAG retrieval score={} prompt_version={} trace_id={}",
                        topScore, promptVersion, traceSupport.currentTraceId());
            }
            return new RetrievalResult(topDocs, topScore, poor);
        } finally {
            span.end();
        }
    }

    private String constructPrompt(String safeQuery,
                                   String promptVersion,
                                   List<Map<String, Object>> docs,
                                   List<Map<String, Object>> toolResults) {
        Span span = traceSupport.startSpan("prompt.construct");
        try (Tracer.SpanInScope ignored = traceSupport.withSpan(span)) {
            StringBuilder sb = new StringBuilder();
            if ("v2".equals(promptVersion)) {
                sb.append("SYSTEM [v2]: Provide concise policy-grounded answers with step-by-step citations.\n");
            } else {
                sb.append("SYSTEM [v1]: You are a helpful customer support assistant.\n");
            }
            if (!docs.isEmpty()) {
                sb.append("CONTEXT:\n");
                for (Map<String, Object> d : docs) {
                    sb.append("- [").append(d.get("id")).append("] ").append(d.get("snippet")).append("\n");
                }
            }
            if (!toolResults.isEmpty()) {
                sb.append("TOOL_OUTPUT: ").append(PiiRedactor.redact(toolResults.toString())).append("\n");
            }
            sb.append("USER: ").append(safeQuery);

            String prompt = PiiRedactor.redact(sb.toString());
            traceSupport.tag(span, "gen_ai.prompt.version", promptVersion);
            traceSupport.tag(span, "prompt.char_length", prompt.length());
            traceSupport.tag(span, "prompt.pii_redacted", true);
            return prompt;
        } finally {
            span.end();
        }
    }

    private McpResult callMcpToolWithRetry(String toolName, String safeQuery, String simulate) {
        long startNs = System.nanoTime();
        int retries = 0;
        boolean simulateRetryLoop = "retry_loop".equals(simulate);
        String status = "error";
        Map<String, Object> payload = new LinkedHashMap<>();

        Span parentSpan = traceSupport.startSpan("mcp.client." + toolName);
        try (Tracer.SpanInScope ignored = traceSupport.withSpan(parentSpan)) {
            traceSupport.tag(parentSpan, "mcp.tool.name", toolName);
            traceSupport.tag(parentSpan, "mcp.max_retries", MAX_MCP_RETRIES);

            for (int attempt = 1; attempt <= MAX_MCP_RETRIES; attempt++) {
                try {
                    String toolMode = (simulateRetryLoop && attempt < MAX_MCP_RETRIES) ? "transient_error" : simulate;
                    String bodyJson = objectMapper.writeValueAsString(Map.of(
                            "query", safeQuery,
                            "simulate", toolMode,
                            "attempt", attempt
                    ));

                    URI uri = URI.create("http://127.0.0.1:" + serverPort + "/mcp/tools/" + toolName);
                    HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                            .uri(uri)
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofSeconds(3))
                            .POST(HttpRequest.BodyPublishers.ofString(bodyJson));

                    // W3C traceparent propagation across outbound HTTP boundary
                    traceSupport.injectTraceparent(reqBuilder);

                    HttpResponse<String> res = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
                    if (res.statusCode() < 400) {
                        JsonNode node = objectMapper.readTree(res.body());
                        payload.put("tool", toolName);
                        payload.put("attempt", attempt);
                        payload.put("status", "ok");
                        payload.put("result", node.path("result").asText("ok"));
                        status = "ok";
                        break;
                    }
                    retries++;
                    log.warn("MCP tool '{}' attempt {}/{} returned HTTP {} trace_id={}",
                            toolName, attempt, MAX_MCP_RETRIES, res.statusCode(), traceSupport.currentTraceId());
                    sleepQuietly(40L * attempt);
                } catch (Exception e) {
                    retries++;
                    log.warn("MCP tool '{}' attempt {}/{} failed: {} trace_id={}",
                            toolName, attempt, MAX_MCP_RETRIES, PiiRedactor.redact(e.getMessage()), traceSupport.currentTraceId());
                    sleepQuietly(40L * attempt);
                }
            }

            if (!"ok".equals(status)) {
                payload.put("tool", toolName);
                payload.put("status", "error");
                payload.put("result", "MCP tool call failed after retries");
            }

            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            traceSupport.tag(parentSpan, "mcp.retry_count", retries);
            traceSupport.tag(parentSpan, "mcp.status", status);
            llmMetrics.recordMcpCall(toolName, status, durationMs, retries);

            return new McpResult(payload, retries);
        } finally {
            parentSpan.end();
        }
    }

    private LlmCallResult callLlm(String endpoint,
                                  String constructedPrompt,
                                  String requestedModel,
                                  String promptVersion,
                                  String simulate,
                                  boolean poorRetrieval) {
        Span span = traceSupport.startSpan("llm.generate");
        try (Tracer.SpanInScope ignored = traceSupport.withSpan(span)) {
            boolean useLive = "live".equals(llmMode) && !apiKey.isBlank();
            String system = useLive ? "google_gemini" : "mock";
            boolean v2Regression = "v2_regression".equals(simulate) || ("v2".equals(promptVersion) && "slow".equals(simulate));

            traceSupport.tag(span, "gen_ai.system", system);
            traceSupport.tag(span, "gen_ai.operation.name", "chat");
            traceSupport.tag(span, "gen_ai.request.model", requestedModel);
            traceSupport.tag(span, "gen_ai.prompt.version", promptVersion);
            traceSupport.tag(span, "llm.mode", system);
            traceSupport.tag(span, "llm.endpoint", endpoint);

            long startNs = System.nanoTime();
            String resolvedModel = requestedModel;
            String text;
            int inputTokens = Math.max(1, (int) Math.ceil(constructedPrompt.length() / 4.0));
            int outputTokens;
            long ttftMs;

            if (useLive) {
                GeminniCostService.GenerationResult result = geminiCostService.generateWithFallback(constructedPrompt, requestedModel);
                resolvedModel = result.model();
                text = extractText(result.responseBody());
                int[] usage = extractTokens(result.responseBody(), inputTokens, text);
                inputTokens = usage[0];
                outputTokens = usage[1];
                long totalMs = (System.nanoTime() - startNs) / 1_000_000L;
                ttftMs = Math.max(40L, totalMs / 3L);
            } else {
                // Offline deterministic mock mode (zero external network dependency)
                int baseLatency = "v2".equals(promptVersion) ? 260 : 120;
                if (v2Regression) {
                    baseLatency = 1650;
                } else if ("slow".equals(simulate)) {
                    baseLatency = 1550;
                }
                ttftMs = Math.max(35L, baseLatency / 3L + ThreadLocalRandom.current().nextInt(25));
                sleepQuietly(baseLatency + ThreadLocalRandom.current().nextInt(60));

                if ("silent_failure".equals(simulate) || (v2Regression && ThreadLocalRandom.current().nextBoolean())) {
                    text = ""; // Empty HTTP 200 silent failure
                } else if (poorRetrieval) {
                    text = "I am sorry, I cannot find relevant information to answer that accurately.";
                } else {
                    text = "[" + promptVersion + " mock] Based on our support policy, your request has been reviewed. "
                            + "Please check your order timeline or reply if you need further assistance.";
                }
                outputTokens = v2Regression ? 180 : Math.max(18, (int) Math.ceil(text.length() / 4.0));
            }

            double costUsd = geminiCostService.estimateCostUsd(resolvedModel, inputTokens, outputTokens);
            double costInr = llmMetrics.usdToInr(costUsd);
            String failureReason = detectSilentFailure(text, poorRetrieval, simulate);
            boolean silentFailure = failureReason != null;

            traceSupport.tag(span, "gen_ai.response.model", resolvedModel);
            traceSupport.tag(span, "gen_ai.usage.input_tokens", inputTokens);
            traceSupport.tag(span, "gen_ai.usage.output_tokens", outputTokens);
            traceSupport.tag(span, "gen_ai.usage.total_tokens", inputTokens + outputTokens);
            traceSupport.tag(span, "llm.ttft_ms", ttftMs);
            traceSupport.tag(span, "llm.cost_usd", costUsd);
            traceSupport.tag(span, "llm.cost_inr", costInr);
            traceSupport.tag(span, "llm.silent_failure", silentFailure);
            if (silentFailure) {
                traceSupport.tag(span, "llm.silent_failure.reason", failureReason);
            }

            return new LlmCallResult(system, resolvedModel, PiiRedactor.redact(text),
                    inputTokens, outputTokens, costUsd, ttftMs, silentFailure, failureReason);
        } finally {
            span.end();
        }
    }

    private String detectSilentFailure(String text, boolean poorRetrieval, String simulate) {
        if ("silent_failure".equals(simulate) || text == null || text.isBlank()) {
            return "empty_http_200_response";
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("cannot find relevant information") || lower.contains("as an ai, i cannot")) {
            return poorRetrieval ? "poor_retrieval_refusal" : "model_refusal";
        }
        return null;
    }

    private String selectTool(String safeQuery) {
        String lower = safeQuery.toLowerCase(Locale.ROOT);
        if (lower.contains("refund") || lower.contains("money")) {
            return "refund_status";
        }
        if (lower.contains("policy") || lower.contains("warranty") || lower.contains("cancel")) {
            return "policy_search";
        }
        if (lower.contains("ticket") || lower.contains("escalate")) {
            return "ticket_create";
        }
        return "order_lookup";
    }

    private double scoreDoc(String queryLower, KbDoc doc) {
        if (queryLower.contains(doc.topic())) {
            return 0.82 + ThreadLocalRandom.current().nextDouble(0.0, 0.16);
        }
        for (String word : doc.content().toLowerCase(Locale.ROOT).split("\\W+")) {
            if (word.length() > 4 && queryLower.contains(word)) {
                return 0.58 + ThreadLocalRandom.current().nextDouble(0.0, 0.22);
            }
        }
        return 0.28 + ThreadLocalRandom.current().nextDouble(0.0, 0.18);
    }

    private String extractText(String raw) {
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
            if (textNode.isTextual()) {
                return textNode.asText();
            }
        } catch (Exception ignored) {
            // plain text fallback
        }
        return raw == null ? "" : raw;
    }

    private int[] extractTokens(String raw, int defaultIn, String text) {
        int in = defaultIn;
        int out = text == null ? 0 : Math.max(1, (int) Math.ceil(text.length() / 4.0));
        try {
            JsonNode usage = objectMapper.readTree(raw).path("usageMetadata");
            if (!usage.isMissingNode()) {
                in = usage.path("promptTokenCount").asInt(in);
                out = usage.path("candidatesTokenCount").asInt(out);
            }
        } catch (Exception ignored) {
            // fallback
        }
        return new int[]{in, out};
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record KbDoc(String id, String topic, String content) {
    }

    private record RetrievalResult(List<Map<String, Object>> docs, double topScore, boolean poor) {
    }

    private record McpResult(Map<String, Object> payload, int retryCount) {
    }

    private record LlmCallResult(String mode,
                                 String model,
                                 String text,
                                 int inputTokens,
                                 int outputTokens,
                                 double costUsd,
                                 long ttftMs,
                                 boolean silentFailure,
                                 String failureReason) {
    }
}
