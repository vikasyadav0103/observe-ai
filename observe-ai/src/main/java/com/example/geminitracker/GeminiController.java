package com.example.geminitracker;

import com.example.geminitracker.observability.LlmMetrics;
import com.example.geminitracker.service.GeminniCostService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.annotation.Timed;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/gemini")
public class GeminiController {

    private final GeminniCostService geminiCostService;
    private final ObjectMapper objectMapper;
    private final LlmMetrics llmMetrics;

    public GeminiController(GeminniCostService geminiCostService,
                            ObjectMapper objectMapper,
                            LlmMetrics llmMetrics) {
        this.geminiCostService = geminiCostService;
        this.objectMapper = objectMapper;
        this.llmMetrics = llmMetrics;
    }

    @GetMapping("/models")
    public Map<String, Object> models() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("defaultModel", geminiCostService.getDefaultModel());
        result.put("models", geminiCostService.getAvailableModels());
        return result;
    }

    @GetMapping("/models/available")
    public ResponseEntity<Map<String, Object>> availableModels() {
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("configured", geminiCostService.getAvailableModels());
            result.put("available", geminiCostService.fetchAvailableModelsFromGoogle());
            return ResponseEntity.ok(result);
        } catch (IllegalStateException e) {
            return errorResponse(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (GeminniCostService.GeminiTimeoutException e) {
            return errorResponse(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
        } catch (GeminniCostService.GeminiApiException e) {
            HttpStatus status = e.getUpstreamStatus() == 503 || e.getUpstreamStatus() <= 0
                    ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            return errorResponse(status, e.getMessage());
        } catch (Exception e) {
            return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, "Gemini API error: " + e.getMessage());
        }
    }

    @GetMapping("/generate")
    @Timed("gemini.api.request.duration")
    public ResponseEntity<Map<String, Object>> generate(
            @RequestParam("prompt") String prompt,
            @RequestParam(value = "model", required = false) String model) {
        long startNanos = System.nanoTime();
        try {
            GeminniCostService.GenerationResult result = geminiCostService.generateWithFallback(prompt, model);
            String resolvedModel = result.model();
            String raw = result.responseBody();
            long latencyMs = (System.nanoTime() - startNanos) / 1_000_000;

            String text = raw;
            int inputTokens = estimateTokens(prompt);
            int outputTokens = 0;

            try {
                JsonNode root = objectMapper.readTree(raw);
                JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
                if (textNode.isTextual()) {
                    text = textNode.asText();
                }
                JsonNode usage = root.path("usageMetadata");
                if (!usage.isMissingNode()) {
                    inputTokens = usage.path("promptTokenCount").asInt(inputTokens);
                    outputTokens = usage.path("candidatesTokenCount").asInt(0);
                } else if (!text.equals(raw)) {
                    outputTokens = estimateTokens(text);
                }
            } catch (Exception ignored) {
                // Plain-text / mocked responses are returned as-is
            }

            double costUsd = geminiCostService.estimateCostUsd(resolvedModel, inputTokens, outputTokens);
            llmMetrics.recordLlmRequest(
                    "/api/gemini/generate",
                    resolvedModel,
                    "v1",
                    "200",
                    (text == null || text.isBlank()) ? "silent_failure" : "ok",
                    latencyMs,
                    -1L,
                    inputTokens,
                    outputTokens,
                    costUsd
            );

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("response", text);
            body.put("text", text);
            body.put("model", resolvedModel);
            body.put("inputTokens", inputTokens);
            body.put("outputTokens", outputTokens);
            body.put("costUsd", costUsd);
            body.put("latencyMs", latencyMs);
            body.put("raw", raw);
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return errorResponse(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (GeminniCostService.GeminiTimeoutException e) {
            return errorResponse(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
        } catch (GeminniCostService.GeminiApiException e) {
            HttpStatus status = e.getUpstreamStatus() == 503 || e.getUpstreamStatus() <= 0
                    ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            return errorResponse(status, e.getMessage());
        } catch (Exception e) {
            return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, "Gemini API error: " + e.getMessage());
        }
    }

    private static ResponseEntity<Map<String, Object>> errorResponse(HttpStatus status, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", message);
        return ResponseEntity.status(status).body(error);
    }

    private static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return Math.max(1, (int) Math.ceil(text.length() / 4.0));
    }
}
