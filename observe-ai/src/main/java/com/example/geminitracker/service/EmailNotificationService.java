package com.example.geminitracker.service;

import com.example.geminitracker.observability.PiiRedactor;
import com.example.geminitracker.observability.TraceSupport;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sends real SMTP emails via JavaMailSender while masking all PII
 * in OpenTelemetry spans and structured logs.
 */
@Service
public class EmailNotificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationService.class);

    private final JavaMailSender mailSender;
    private final TraceSupport traceSupport;
    private final String fromAddress;

    public EmailNotificationService(JavaMailSender mailSender,
                                    TraceSupport traceSupport,
                                    @Value("${spring.mail.username:}") String fromAddress) {
        this.mailSender = mailSender;
        this.traceSupport = traceSupport;
        this.fromAddress = fromAddress == null ? "" : fromAddress.trim();
    }

    public Map<String, Object> sendEmail(String to, String subject, String body) {
        if (fromAddress.isBlank()) {
            throw new IllegalStateException("SMTP username is not configured (set SPRING_MAIL_USERNAME and SPRING_MAIL_PASSWORD in .env)");
        }
        if (to == null || to.isBlank()) {
            throw new IllegalArgumentException("Recipient email 'to' is required");
        }

        String safeTo = PiiRedactor.redact(to.trim());
        String safeBody = PiiRedactor.redact(body == null ? "" : body);
        String finalSubject = (subject == null || subject.isBlank())
                ? "Track 4 Observability Support Update"
                : subject.trim();

        Span span = traceSupport.startSpan("email.send");
        try (Tracer.SpanInScope ignored = traceSupport.withSpan(span)) {
            traceSupport.tag(span, "email.recipient", safeTo);
            traceSupport.tag(span, "email.pii_redacted", true);

            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromAddress);
            message.setTo(to.trim());
            message.setSubject(finalSubject);
            message.setText(body == null ? "" : body);

            mailSender.send(message);

            String traceId = traceSupport.currentTraceId();
            log.info("Email sent via SMTP to={} subject=\"{}\" trace_id={} body_preview=\"{}\"",
                    safeTo, PiiRedactor.redact(finalSubject), traceId, PiiRedactor.redactAndTruncate(safeBody, 80));

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("sent", true);
            result.put("toRedacted", safeTo);
            result.put("subject", finalSubject);
            result.put("traceId", traceId);
            result.put("message", "Email dispatched successfully via SMTP");
            return result;
        } finally {
            span.end();
        }
    }
}
