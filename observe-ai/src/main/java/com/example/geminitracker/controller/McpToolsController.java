package com.example.geminitracker.controller;

import com.example.geminitracker.observability.PiiRedactor;
import com.example.geminitracker.observability.TraceSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Offline MCP tool server endpoints (/mcp/tools/*).
 * Spring MVC + Micrometer OTel automatically extracts inbound W3C traceparent
 * so these tool executions join the caller's distributed trace in Tempo.
 */
@RestController
@RequestMapping("/mcp/tools")
public class McpToolsController {

    private static final Logger log = LoggerFactory.getLogger(McpToolsController.class);
    private static final List<String> TOOLS = List.of("order_lookup", "refund_status", "policy_search", "ticket_create");

    private final TraceSupport traceSupport;

    public McpToolsController(TraceSupport traceSupport) {
        this.traceSupport = traceSupport;
    }

    @GetMapping
    public Map<String, Object> listTools() {
        return Map.of("tools", TOOLS);
    }

    @PostMapping("/{toolName}")
    public ResponseEntity<Map<String, Object>> invokeTool(
            @PathVariable("toolName") String toolName,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestBody(required = false) Map<String, Object> body) {
        String simulate = body == null ? "none" : String.valueOf(body.getOrDefault("simulate", "none"));
        String query = body == null ? "" : PiiRedactor.redact(String.valueOf(body.getOrDefault("query", "")));
        int attempt = parseAttempt(body);

        log.info("MCP tool invoked tool={} attempt={} simulate={} traceparent_present={} trace_id={} query=\"{}\"",
                toolName, attempt, simulate, traceparent != null && !traceparent.isBlank(),
                traceSupport.currentTraceId(), query);

        if ("transient_error".equals(simulate)) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("tool", toolName, "error", "Upstream MCP tool temporary failure"));
        }

        if (!TOOLS.contains(toolName)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Unknown MCP tool: " + toolName));
        }

        String result = switch (toolName) {
            case "refund_status" -> "Refund is APPROVED and scheduled to settle within 5 business days.";
            case "policy_search" -> "Policy match: Standard 12-month warranty and free pre-dispatch cancellation apply.";
            case "ticket_create" -> "Created support ticket reference #SUP-2026-MOCK for follow-up.";
            default -> "Order is IN_TRANSIT via Express courier; expected delivery within 24 hours.";
        };

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("tool", toolName);
        response.put("status", "ok");
        response.put("traceId", traceSupport.currentTraceId());
        response.put("result", result);
        return ResponseEntity.ok(response);
    }

    private static int parseAttempt(Map<String, Object> body) {
        if (body == null || !body.containsKey("attempt")) {
            return 1;
        }
        try {
            return Integer.parseInt(String.valueOf(body.get("attempt")));
        } catch (NumberFormatException e) {
            return 1;
        }
    }
}
