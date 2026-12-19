package com.example.geminitracker.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.prometheus.client.exemplars.tracer.common.SpanContextSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Enables Prometheus OpenMetrics Exemplars (trace_id / span_id attached to
 * histogram buckets and counters) using the active Micrometer OTel span.
 */
@Configuration
public class ExemplarConfig {

    @Bean
    public SpanContextSupplier spanContextSupplier(Tracer tracer) {
        return new SpanContextSupplier() {
            @Override
            public String getTraceId() {
                Span span = tracer.currentSpan();
                TraceContext ctx = span != null ? span.context() : null;
                return ctx != null ? ctx.traceId() : null;
            }

            @Override
            public String getSpanId() {
                Span span = tracer.currentSpan();
                TraceContext ctx = span != null ? span.context() : null;
                return ctx != null ? ctx.spanId() : null;
            }

            @Override
            public boolean isSampled() {
                Span span = tracer.currentSpan();
                TraceContext ctx = span != null ? span.context() : null;
                return ctx != null && Boolean.TRUE.equals(ctx.sampled());
            }
        };
    }
}
