package com.example.geminitracker.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

import java.net.http.HttpRequest;
import java.util.Optional;

/**
 * Helper for active trace context lookup, W3C traceparent injection,
 * and safe gen_ai.* span tagging (all string values are PII-redacted).
 */
@Component
public class TraceSupport {

    private final Tracer tracer;

    public TraceSupport(Tracer tracer) {
        this.tracer = tracer;
    }

    public String currentTraceId() {
        Span span = tracer.currentSpan();
        return span != null && span.context() != null ? span.context().traceId() : "";
    }

    public String currentSpanId() {
        Span span = tracer.currentSpan();
        return span != null && span.context() != null ? span.context().spanId() : "";
    }

    /**
     * Injects W3C traceparent header onto an outbound JDK HttpRequest builder
     * so downstream HTTP services (e.g. /mcp/tools/*) join the exact same trace.
     */
    public void injectTraceparent(HttpRequest.Builder requestBuilder) {
        Span span = tracer.currentSpan();
        if (span == null || span.context() == null) {
            return;
        }
        TraceContext ctx = span.context();
        String traceId = normalizeHex(ctx.traceId(), 32);
        String spanId = normalizeHex(ctx.spanId(), 16);
        if (traceId == null || spanId == null) {
            return;
        }
        boolean sampled = Optional.ofNullable(ctx.sampled()).orElse(true);
        String flags = sampled ? "01" : "00";
        requestBuilder.header("traceparent", "00-" + traceId + "-" + spanId + "-" + flags);
    }

    public Span startSpan(String name) {
        return tracer.nextSpan().name(name).start();
    }

    public Tracer.SpanInScope withSpan(Span span) {
        return tracer.withSpan(span);
    }

    public void tag(Span span, String key, String value) {
        if (span != null && key != null && value != null) {
            span.tag(key, PiiRedactor.redact(value));
        }
    }

    public void tag(Span span, String key, long value) {
        if (span != null && key != null) {
            span.tag(key, String.valueOf(value));
        }
    }

    public void tag(Span span, String key, double value) {
        if (span != null && key != null) {
            span.tag(key, String.format(java.util.Locale.ROOT, "%.6f", value));
        }
    }

    public void tag(Span span, String key, boolean value) {
        if (span != null && key != null) {
            span.tag(key, String.valueOf(value));
        }
    }

    private static String normalizeHex(String raw, int expectedLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String hex = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (hex.length() == expectedLen) {
            return hex;
        }
        if (hex.length() < expectedLen) {
            return "0".repeat(expectedLen - hex.length()) + hex;
        }
        return hex.substring(hex.length() - expectedLen);
    }
}
