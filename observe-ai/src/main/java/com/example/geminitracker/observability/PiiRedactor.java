package com.example.geminitracker.observability;

import java.util.regex.Pattern;

/**
 * Masks sensitive customer PII (emails, phone numbers, Indian PAN IDs, API keys)
 * before telemetry is emitted to logs, spans, or error responses.
 */
public final class PiiRedactor {

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[a-zA-Z0-9._%+\\-]+@[a-zA-Z0-9.\\-]+\\.[a-zA-Z]{2,}");

    // Indian PAN format: 5 uppercase letters + 4 digits + 1 uppercase letter (e.g. ABCDE1234F)
    private static final Pattern PAN_PATTERN = Pattern.compile(
            "\\b[A-Z]{5}[0-9]{4}[A-Z]\\b");

    // Indian mobile numbers (+91 / 91 / 0 prefix) and general international 10-15 digit phone patterns
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "(?:\\+?\\d{1,3}[\\s\\-.]?)?(?:\\(?\\d{3,5}\\)?[\\s\\-.]?)?\\d{3,5}[\\s\\-.]?\\d{4}\\b");

    // Gemini / Google API keys and query parameter key values
    private static final Pattern GOOGLE_KEY_PATTERN = Pattern.compile("AIza[0-9A-Za-z_\\-]{20,}");
    private static final Pattern QUERY_KEY_PATTERN = Pattern.compile("([?&]key=)[^&\\s]+");

    private PiiRedactor() {
    }

    public static String redact(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String sanitized = QUERY_KEY_PATTERN.matcher(input).replaceAll("$1[REDACTED_KEY]");
        sanitized = GOOGLE_KEY_PATTERN.matcher(sanitized).replaceAll("[REDACTED_KEY]");
        sanitized = EMAIL_PATTERN.matcher(sanitized).replaceAll("[REDACTED_EMAIL]");
        sanitized = PAN_PATTERN.matcher(sanitized).replaceAll("[REDACTED_PAN]");
        sanitized = PHONE_PATTERN.matcher(sanitized).replaceAll(match -> {
            String digits = match.group().replaceAll("\\D", "");
            if (digits.length() >= 10 && digits.length() <= 13) {
                return "[REDACTED_PHONE]";
            }
            return match.group();
        });
        return sanitized;
    }

    public static boolean containsPii(String input) {
        if (input == null || input.isEmpty()) {
            return false;
        }
        return !input.equals(redact(input));
    }

    public static String redactAndTruncate(String input, int maxLength) {
        String redacted = redact(input);
        if (redacted == null || redacted.length() <= maxLength) {
            return redacted;
        }
        return redacted.substring(0, maxLength) + "...";
    }
}
