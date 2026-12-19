package com.example.geminitracker.service;

import com.example.geminitracker.observability.PiiRedactor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Service
public class GeminniCostService {

    private static final Logger log = LoggerFactory.getLogger(GeminniCostService.class);

    private static final String GEMINI_API_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";

    // Approximate pricing per 1K tokens (USD) per model: {input, output}
    private static final Map<String, double[]> MODEL_PRICING_PER_K = Map.of(
            "gemini-flash-latest", new double[]{0.0003, 0.0025},
            "gemini-3.5-flash-lite", new double[]{0.0001, 0.0004},
            "gemini-3.5-flash", new double[]{0.0003, 0.0025},
            "gemini-2.5-flash", new double[]{0.0003, 0.0025},
            "gemini-2.5-flash-lite", new double[]{0.0001, 0.0004},
            "gemini-2.5-pro", new double[]{0.00125, 0.010},
            "gemini-2.0-flash", new double[]{0.0001, 0.0004},
            "gemini-2.0-flash-lite", new double[]{0.000075, 0.0003}
    );
    private static final double[] DEFAULT_PRICING_PER_K = new double[]{0.001, 0.002};
    private static final List<String> FALLBACK_MODELS = List.of(
            "gemini-3.5-flash-lite", "gemini-3.5-flash", "gemini-flash-latest", "gemini-2.5-pro");

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final String apiKey;
    private final String defaultModel;
    private final List<String> availableModels;
    private final int requestTimeoutSeconds;
    private final boolean fallbackEnabled;
    private final int maxAttempts;
    private final Counter tokenCounter;
    private final Counter promptTokenCounter;
    private final Counter completionTokenCounter;
    private final Counter costCounter;
    private final Timer apiLatencyTimer;

    public GeminniCostService(MeterRegistry meterRegistry,
                              ObjectMapper objectMapper,
                              @Value("${GOOGLE_API_KEY:}") String apiKey,
                              @Value("${GEMINI_MODELS:}") String modelsCsv,
                              @Value("${GEMINI_MODEL:gemini-3.5-flash-lite}") String defaultModel,
                              @Value("${GEMINI_CONNECT_TIMEOUT_SECONDS:10}") String connectTimeoutRaw,
                              @Value("${GEMINI_REQUEST_TIMEOUT_SECONDS:20}") String requestTimeoutRaw,
                              @Value("${GEMINI_PROXY_HOST:}") String proxyHost,
                              @Value("${GEMINI_PROXY_PORT:}") String proxyPort,
                              @Value("${HTTPS_PROXY:}") String httpsProxy,
                              @Value("${GEMINI_FALLBACK_ENABLED:true}") String fallbackEnabledRaw,
                              @Value("${GEMINI_MAX_ATTEMPTS:3}") String maxAttemptsRaw) {
        this.meterRegistry = meterRegistry;
        this.objectMapper = objectMapper;
        this.apiKey = apiKey;
        this.defaultModel = (defaultModel == null || defaultModel.isBlank())
                ? "gemini-3.5-flash-lite" : defaultModel.trim();
        this.availableModels = parseModels(modelsCsv, this.defaultModel);

        int connectTimeoutSeconds = parsePositiveInt(connectTimeoutRaw, 10);
        this.requestTimeoutSeconds = parsePositiveInt(requestTimeoutRaw, 20);
        this.fallbackEnabled = fallbackEnabledRaw == null || fallbackEnabledRaw.isBlank()
                || !"false".equalsIgnoreCase(fallbackEnabledRaw.trim());
        this.maxAttempts = parsePositiveInt(maxAttemptsRaw, 3);

        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds));

        InetSocketAddress proxyAddress = resolveProxy(proxyHost, proxyPort, httpsProxy);
        if (proxyAddress != null) {
            builder.proxy(ProxySelector.of(proxyAddress));
            log.info("Gemini HTTP client using proxy {}:{}", proxyAddress.getHostString(), proxyAddress.getPort());
        } else {
            // Honour JVM system properties such as -Dhttps.proxyHost / -Dhttps.proxyPort
            builder.proxy(ProxySelector.getDefault());
        }

        this.httpClient = builder.build();

        this.tokenCounter = meterRegistry.counter("gemini.tokens_total");
        this.promptTokenCounter = meterRegistry.counter("gemini.tokens.prompt");
        this.completionTokenCounter = meterRegistry.counter("gemini.tokens.completion");
        this.costCounter = meterRegistry.counter("gemini.cost_usd");
        this.apiLatencyTimer = meterRegistry.timer("gemini.api.latency");

        log.info("Gemini configured: defaultModel={}, availableModels={}, requestTimeout={}s, fallbackEnabled={}, maxAttempts={}, apiKeyConfigured={}",
                this.defaultModel, this.availableModels, this.requestTimeoutSeconds, this.fallbackEnabled, this.maxAttempts,
                this.apiKey != null && !this.apiKey.isBlank());
    }

    public List<String> getAvailableModels() {
        return availableModels;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    /**
     * Resolves a requested model name (falls back to the default model when blank).
     * Throws IllegalArgumentException if the model is not in the configured list.
     */
    public String resolveModel(String requestedModel) {
        String model = (requestedModel == null || requestedModel.isBlank())
                ? defaultModel : requestedModel.trim();
        if (!availableModels.contains(model)) {
            throw new IllegalArgumentException(
                    "Unsupported model '" + model + "'. Available models: " + String.join(", ", availableModels));
        }
        return model;
    }

    /**
     * Estimates cost in USD for the given model and token counts.
     */
    public double estimateCostUsd(String model, int promptTokens, int completionTokens) {
        String key = (model == null || model.isBlank()) ? defaultModel : model.trim().toLowerCase(Locale.ROOT);
        double[] rates = MODEL_PRICING_PER_K.getOrDefault(key, DEFAULT_PRICING_PER_K);
        return (promptTokens * rates[0] + completionTokens * rates[1]) / 1000.0;
    }

    public String generateContent(String prompt) {
        return generateContent(prompt, null);
    }

    public String generateContent(String prompt, String requestedModel) {
        return callModel(prompt, resolveModel(requestedModel));
    }

    /**
     * Queries Google's ListModels API with the configured key and returns the model names
     * that support generateContent. Useful for discovering which models your key can use.
     */
    public List<String> fetchAvailableModelsFromGoogle() {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("GOOGLE_API_KEY not set (configure it in .env)");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models"))
                    .header("x-goog-api-key", apiKey)
                    .timeout(Duration.ofSeconds(requestTimeoutSeconds))
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new GeminiApiException(response.statusCode(),
                        "Gemini API returned HTTP " + response.statusCode() + ": " + PiiRedactor.redactAndTruncate(response.body(), 300));
            }

            JsonNode root = objectMapper.readTree(response.body());
            List<String> result = new ArrayList<>();
            for (JsonNode model : root.path("models")) {
                String name = model.path("name").asText("");
                if (name.startsWith("models/")) {
                    name = name.substring("models/".length());
                }
                if (name.isEmpty()) {
                    continue;
                }
                boolean supportsGenerateContent = false;
                for (JsonNode method : model.path("supportedGenerationMethods")) {
                    if ("generateContent".equals(method.asText())) {
                        supportsGenerateContent = true;
                        break;
                    }
                }
                if (supportsGenerateContent) {
                    result.add(name);
                }
            }
            return result;
        } catch (GeminiApiException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            throw new GeminiTimeoutException(
                    "Timed out listing Gemini models. Check internet/VPN/proxy settings.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GeminiApiException(0, "Interrupted while listing Gemini models", e);
        } catch (IOException e) {
            throw new GeminiApiException(0, "Could not reach Gemini API: " + e.getMessage(), e);
        }
    }

    /**
     * Calls the requested (or default) model and, when it is overloaded / rate-limited / times out,
     * automatically falls back to the other configured models in order.
     */
    public GenerationResult generateWithFallback(String prompt, String requestedModel) {
        String primaryModel = resolveModel(requestedModel);

        List<String> candidates = new ArrayList<>();
        candidates.add(primaryModel);
        if (fallbackEnabled) {
            // Try current known-good models first so stale .env lists cannot block fallback
            for (String m : FALLBACK_MODELS) {
                if (!candidates.contains(m)) {
                    candidates.add(m);
                }
            }
            for (String m : availableModels) {
                if (!candidates.contains(m)) {
                    candidates.add(m);
                }
            }
        }
        int attempts = Math.min(Math.max(1, maxAttempts), candidates.size());

        List<String> failures = new ArrayList<>();
        RuntimeException lastError = null;

        for (int i = 0; i < attempts; i++) {
            String model = candidates.get(i);
            try {
                String body = callModel(prompt, model);
                if (i > 0) {
                    log.info("Fallback succeeded using model '{}' after {} failed attempt(s)", model, i);
                }
                return new GenerationResult(model, body);
            } catch (GeminiTimeoutException e) {
                lastError = e;
                failures.add(model + ": timeout");
                log.warn("Model '{}' timed out (attempt {}/{}); considering fallback", model, i + 1, attempts);
                if (!fallbackEnabled) {
                    throw e;
                }
            } catch (GeminiApiException e) {
                lastError = e;
                failures.add(model + ": HTTP " + e.getUpstreamStatus() + " " + firstLine(e.getMessage()));
                log.warn("Model '{}' failed (attempt {}/{}) with HTTP {}; considering fallback",
                        model, i + 1, attempts, e.getUpstreamStatus());
                if (!fallbackEnabled || !isFallbackStatus(e.getUpstreamStatus())) {
                    throw e;
                }
            }
        }

        throw new GeminiApiException(503,
                "All configured models failed after " + attempts + " attempt(s): " + String.join(" | ", failures),
                lastError);
    }

    private String callModel(String prompt, String model) {
        long startNanos = System.nanoTime();

        try {
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException("GOOGLE_API_KEY not set (configure it in .env)");
            }

            ObjectNode payload = objectMapper.createObjectNode();
            ArrayNode contents = payload.putArray("contents");
            ObjectNode content = contents.addObject();
            content.put("role", "user");
            ArrayNode parts = content.putArray("parts");
            parts.addObject().put("text", prompt);

            String url = String.format(GEMINI_API_URL, model);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .timeout(Duration.ofSeconds(requestTimeoutSeconds))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            if (response.statusCode() >= 400) {
                apiLatencyTimer.record(latencyMs, TimeUnit.MILLISECONDS);
                meterRegistry.counter("gemini.model.requests", "model", model, "status", "error").increment();
                String safeBody = PiiRedactor.redactAndTruncate(firstLine(response.body()), 200);
                log.warn("Gemini model '{}' returned HTTP {}: {}", model, response.statusCode(), safeBody);
                throw new GeminiApiException(response.statusCode(),
                        "Gemini API returned HTTP " + response.statusCode() + ": " + safeBody);
            }

            String responseBody = response.body();
            int promptTokens = estimateTokens(prompt);
            int completionTokens = 0;

            try {
                JsonNode root = objectMapper.readTree(responseBody);
                JsonNode usage = root.path("usageMetadata");
                if (!usage.isMissingNode()) {
                    promptTokens = usage.path("promptTokenCount").asInt(promptTokens);
                    completionTokens = usage.path("candidatesTokenCount").asInt(0);
                }
                JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
                if (textNode.isTextual() && completionTokens <= 0) {
                    completionTokens = estimateTokens(textNode.asText());
                }
            } catch (Exception ignored) {
                // Response body was not JSON; fall back to token estimates
            }

            int totalTokens = promptTokens + completionTokens;
            tokenCounter.increment(totalTokens);
            promptTokenCounter.increment(promptTokens);
            completionTokenCounter.increment(completionTokens);

            double totalCost = estimateCostUsd(model, promptTokens, completionTokens);
            costCounter.increment(totalCost);

            meterRegistry.counter("gemini.model.tokens", "model", model).increment(totalTokens);
            meterRegistry.counter("gemini.model.cost_usd", "model", model).increment(totalCost);
            meterRegistry.counter("gemini.model.requests", "model", model, "status", "success").increment();

            apiLatencyTimer.record(latencyMs, TimeUnit.MILLISECONDS);

            return responseBody;
        } catch (GeminiTimeoutException | GeminiApiException | IllegalArgumentException e) {
            throw e;
        } catch (HttpConnectTimeoutException e) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            apiLatencyTimer.record(latencyMs, TimeUnit.MILLISECONDS);
            meterRegistry.counter("gemini.model.requests", "model", model, "status", "connection_error").increment();
            log.warn("Connecting to Gemini API for model '{}' timed out: {}", model, e.getMessage());
            // upstreamStatus 0 means network-level failure (not retried on other models)
            throw new GeminiApiException(0,
                    "Connection to generativelanguage.googleapis.com timed out. "
                            + "Check internet/VPN access or configure GEMINI_PROXY_HOST and GEMINI_PROXY_PORT in .env.",
                    e);
        } catch (HttpTimeoutException e) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            apiLatencyTimer.record(latencyMs, TimeUnit.MILLISECONDS);
            meterRegistry.counter("gemini.model.requests", "model", model, "status", "timeout").increment();
            log.warn("Gemini model '{}' timed out after {} ms", model, latencyMs);
            throw new GeminiTimeoutException(
                    "Request to Gemini model '" + model + "' timed out after " + requestTimeoutSeconds
                            + "s. The model may be overloaded; trying another model or retrying later may help.",
                    e);
        } catch (ConnectException e) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            apiLatencyTimer.record(latencyMs, TimeUnit.MILLISECONDS);
            meterRegistry.counter("gemini.model.requests", "model", model, "status", "connection_error").increment();
            log.warn("Could not connect to Gemini API for model '{}': {}", model, e.getMessage());
            throw new GeminiApiException(0,
                    "Could not connect to Gemini API (" + e.getMessage()
                            + "). Check internet/VPN access or configure GEMINI_PROXY_HOST and GEMINI_PROXY_PORT in .env.",
                    e);
        } catch (UnknownHostException e) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            apiLatencyTimer.record(latencyMs, TimeUnit.MILLISECONDS);
            meterRegistry.counter("gemini.model.requests", "model", model, "status", "connection_error").increment();
            log.warn("Could not resolve generativelanguage.googleapis.com: {}", e.getMessage());
            throw new GeminiApiException(0,
                    "Could not resolve generativelanguage.googleapis.com. Check DNS/internet connectivity or proxy settings.",
                    e);
        } catch (RuntimeException e) {
            log.error("Gemini call failed for model '{}': {}", model, e.getMessage());
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            apiLatencyTimer.record(latencyMs, TimeUnit.MILLISECONDS);
            log.error("Gemini call failed for model '{}'", model, e);
            throw new RuntimeException("Gemini API call failed: " + e.getMessage(), e);
        }
    }

    private static boolean isFallbackStatus(int status) {
        // 404 = model name unavailable/retired -> try another configured model
        // 429 = rate limited, 5xx = overloaded/unavailable
        return status == 404 || status == 429 || (status >= 500 && status <= 599);
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        String line = PiiRedactor.redact(message.split("\\R", 2)[0].trim());
        return line.length() > 200 ? line.substring(0, 200) + "..." : line;
    }

    private static List<String> parseModels(String csv, String defaultModel) {
        Set<String> models = new LinkedHashSet<>();
        if (csv != null) {
            for (String part : csv.split(",")) {
                String candidate = part.trim();
                if (!candidate.isEmpty()) {
                    models.add(candidate);
                }
            }
        }
        // Always keep the current known-good models available, even if .env has an older list
        models.addAll(FALLBACK_MODELS);
        if (!models.contains(defaultModel)) {
            models.add(defaultModel);
        }
        return List.copyOf(new ArrayList<>(models));
    }

    private static int parsePositiveInt(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static InetSocketAddress resolveProxy(String proxyHost, String proxyPort, String httpsProxy) {
        try {
            if (proxyHost != null && !proxyHost.isBlank() && proxyPort != null && !proxyPort.isBlank()) {
                int port = Integer.parseInt(proxyPort.trim());
                if (port > 0) {
                    return new InetSocketAddress(proxyHost.trim(), port);
                }
            }
            if (httpsProxy != null && !httpsProxy.isBlank()) {
                String value = httpsProxy.trim();
                if (!value.contains("://")) {
                    value = "http://" + value;
                }
                URI uri = URI.create(value);
                if (uri.getHost() != null) {
                    int port = uri.getPort() > 0 ? uri.getPort() : 8080;
                    return new InetSocketAddress(uri.getHost(), port);
                }
            }
        } catch (Exception e) {
            log.warn("Ignoring invalid proxy configuration: {}", e.getMessage());
        }
        return null;
    }

    private static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return Math.max(1, (int) Math.ceil(text.length() / 4.0));
    }

    /** Result of a successful generation, including which model actually answered. */
    public record GenerationResult(String model, String responseBody) {
    }

    /** Thrown when the Gemini API request times out. */
    public static class GeminiTimeoutException extends RuntimeException {
        public GeminiTimeoutException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Thrown when the Gemini API returns an error status or is unreachable.
     * upstreamStatus is the HTTP status from Gemini, or 0 for network-level failures.
     */
    public static class GeminiApiException extends RuntimeException {
        private final int upstreamStatus;

        public GeminiApiException(int upstreamStatus, String message) {
            super(message);
            this.upstreamStatus = upstreamStatus;
        }

        public GeminiApiException(int upstreamStatus, String message, Throwable cause) {
            super(message, cause);
            this.upstreamStatus = upstreamStatus;
        }

        public int getUpstreamStatus() {
            return upstreamStatus;
        }
    }
}
